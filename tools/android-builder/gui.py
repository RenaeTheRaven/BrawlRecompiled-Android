#!/usr/bin/env python3
"""The builder's window: a page served on this PC only (127.0.0.1) and opened in your browser. Pick your copy of
Brawl, press Build, then install the APK on a device plugged in over USB. Needs only Python 3.9+, on Linux or Windows.
"""
import json
import os
import secrets
import signal
import string
import subprocess
import sys
import threading
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

sys.path.insert(0, str(Path(__file__).resolve().parent))
import builder  # noqa: E402

TOKEN = secrets.token_urlsafe(16)
DISC_SUFFIXES = (".wbfs", ".iso")


class Build:
    def __init__(self):
        self.lock = threading.Lock()
        self.proc = None
        self.reset()

    def reset(self):
        self.log = []
        self.step, self.steps, self.title = 0, len(builder.STEPS), ""
        self.progress = None
        self.state = "idle"  # idle | running | done | failed | cancelled
        self.error = ""
        self.apk = str(builder.APK) if builder.APK.exists() else ""

    def start(self, disc, jobs, accept):
        with self.lock:
            if self.state == "running":
                return False
            self.reset()
            self.state = "running"
            cmd = [sys.executable, "-u", str(Path(builder.__file__)), disc, "--jobs", str(jobs)]
            if accept:
                cmd.append("--accept-android-licenses")
            kw = {"creationflags": subprocess.CREATE_NEW_PROCESS_GROUP} if os.name == "nt" else {"start_new_session": True}
            self.proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                                         text=True, encoding="utf-8", errors="replace", bufsize=1, **kw)
        threading.Thread(target=self._read, daemon=True).start()
        return True

    def _read(self):
        for line in self.proc.stdout:
            line = line.rstrip("\n")
            with self.lock:
                if line.startswith("@@step "):
                    _, n, total, title = line.split(" ", 3)
                    self.step, self.steps, self.title, self.progress = int(n), int(total), title, None
                elif line.startswith("@@progress "):
                    done, total = line.split()[1:3]
                    self.progress = [int(done), int(total)]
                elif line.startswith("@@done "):
                    self.apk = line[7:]
                elif line.startswith("@@error "):
                    self.error = line[8:]
                else:
                    self.log.append(line)
                    del self.log[:-400]
        code = self.proc.wait()
        with self.lock:
            if self.state == "running":
                self.state = "done" if code == 0 else "failed"
                if code != 0 and not self.error:
                    self.error = f"the build stopped (exit code {code})"

    def cancel(self):
        with self.lock:
            if self.state != "running" or not self.proc:
                return
            self.state = "cancelled"
            self.error = "cancelled"
            if os.name == "nt":
                subprocess.run(["taskkill", "/T", "/F", "/PID", str(self.proc.pid)], capture_output=True)
            else:
                try:
                    os.killpg(self.proc.pid, signal.SIGTERM)
                except ProcessLookupError:
                    pass

    def status(self):
        with self.lock:
            return {"state": self.state, "step": self.step, "steps": self.steps, "title": self.title,
                    "progress": self.progress, "log": self.log[-200:], "error": self.error, "apk": self.apk}


BUILD = Build()


def adb_path():
    for sdk in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"), builder.TC / "android-sdk"):
        if sdk:
            adb = Path(sdk) / "platform-tools" / f"adb{builder.EXE}"
            if adb.exists():
                return adb
    from shutil import which
    found = which("adb")
    return Path(found) if found else None


def devices():
    adb = adb_path()
    if not adb:
        return {"adb": False, "devices": []}
    try:
        out = subprocess.run([str(adb), "devices", "-l"], capture_output=True, text=True, timeout=10).stdout
    except (OSError, subprocess.TimeoutExpired):
        return {"adb": True, "devices": []}
    found = []
    for line in out.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2:
            model = next((p.split(":", 1)[1] for p in parts if p.startswith("model:")), "")
            found.append({"serial": parts[0], "state": parts[1], "model": model.replace("_", " ")})
    return {"adb": True, "devices": found}


def install(serial):
    adb = adb_path()
    if not adb or not builder.APK.exists():
        return {"ok": False, "message": "no APK or no adb yet: build first"}
    r = subprocess.run([str(adb), "-s", serial, "install", "-r", str(builder.APK)], capture_output=True, text=True)
    out = (r.stdout + r.stderr).strip().splitlines()
    return {"ok": r.returncode == 0 and any("Success" in l for l in out), "message": out[-1] if out else ""}


def list_dir(path):
    """Folders and disc images in a folder, for the picker; '' lists the starting places (and drives on Windows)."""
    if not path:
        places = [{"name": "Home", "path": str(Path.home()), "kind": "dir"}]
        for name in ("Downloads", "Desktop", "Documents", "Games"):
            p = Path.home() / name
            if p.is_dir():
                places.append({"name": name, "path": str(p), "kind": "dir"})
        if os.name == "nt":
            for letter in string.ascii_uppercase:
                if os.path.exists(f"{letter}:\\"):
                    places.append({"name": f"{letter}:", "path": f"{letter}:\\", "kind": "dir"})
        else:
            for p in ("/run/media", "/media", "/mnt"):
                if os.path.isdir(p):
                    places.append({"name": p, "path": p, "kind": "dir"})
        return {"path": "", "parent": None, "entries": places}
    p = Path(path)
    entries = []
    try:
        for child in sorted(p.iterdir(), key=lambda c: c.name.lower()):
            if child.name.startswith("."):
                continue
            try:
                if child.is_dir():
                    disc = builder.extracted_root(child) is not None
                    entries.append({"name": child.name, "path": str(child), "kind": "disc-dir" if disc else "dir"})
                elif child.suffix.lower() in DISC_SUFFIXES:
                    entries.append({"name": child.name, "path": str(child), "kind": "disc",
                                    "size": child.stat().st_size})
            except OSError:
                continue
    except OSError as e:
        return {"path": str(p), "parent": str(p.parent) if p.parent != p else "", "entries": [], "error": str(e)}
    parent = str(p.parent) if p.parent != p else ""
    return {"path": str(p), "parent": parent, "entries": entries,
            "here_is_disc": builder.extracted_root(p) is not None}


def check(path):
    p = Path(path)
    gid = builder.game_id(p)
    parts = builder.disc_parts(p) if p.is_file() else [p]
    if gid == builder.GAME_ID:
        return {"ok": True, "message": "Super Smash Bros. Brawl (USA, RSBE01)"
                + (f", {len(parts)} parts" if len(parts) > 1 else "")}
    if gid:
        return {"ok": False, "message": f"game ID {gid.decode('ascii', 'replace')}: this build needs Brawl (USA), RSBE01"}
    return {"ok": False, "message": "not a Wii disc image or extracted disc folder"}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _send(self, code, body, ctype="application/json"):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def _authorized(self):
        return self.headers.get("X-Token") == TOKEN

    def do_GET(self):
        url = urlparse(self.path)
        if url.path == "/":
            page = (Path(__file__).with_name("gui.html")).read_text(encoding="utf-8")
            page = page.replace("__TOKEN__", TOKEN).replace("__JOBS__", str(builder.default_jobs())) \
                       .replace("__CPUS__", str(os.cpu_count() or 1))
            return self._send(200, page.encode(), "text/html; charset=utf-8")
        if not self._authorized():
            return self._send(403, {"error": "forbidden"})
        q = {k: v[0] for k, v in parse_qs(url.query).items()}
        if url.path == "/api/ls":
            return self._send(200, list_dir(q.get("path", "")))
        if url.path == "/api/check":
            return self._send(200, check(q.get("path", "")))
        if url.path == "/api/status":
            return self._send(200, BUILD.status())
        if url.path == "/api/devices":
            return self._send(200, devices())
        self._send(404, {"error": "not found"})

    def do_POST(self):
        if not self._authorized():
            return self._send(403, {"error": "forbidden"})
        length = int(self.headers.get("Content-Length") or 0)
        body = json.loads(self.rfile.read(length) or b"{}")
        if self.path == "/api/build":
            ok = BUILD.start(body["disc"], int(body.get("jobs") or builder.default_jobs()), bool(body.get("accept")))
            return self._send(200, {"ok": ok})
        if self.path == "/api/cancel":
            BUILD.cancel()
            return self._send(200, {"ok": True})
        if self.path == "/api/install":
            return self._send(200, install(body["serial"]))
        if self.path == "/api/open-folder":
            folder = str(builder.DIST if builder.DIST.exists() else builder.ROOT)
            if os.name == "nt":
                os.startfile(folder)  # noqa: S606
            else:
                subprocess.Popen(["xdg-open", folder], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            return self._send(200, {"ok": True})
        self._send(404, {"error": "not found"})


def main():
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    url = f"http://127.0.0.1:{server.server_address[1]}/"
    print(f"Brawl Recompiled for Android - builder\nOpen {url} if your browser didn't open by itself.\n"
          f"Keep this window open while building; close it (or press Ctrl+C) when you're done.", flush=True)
    if "--no-browser" not in sys.argv:
        threading.Timer(0.5, lambda: webbrowser.open(url)).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        BUILD.cancel()


if __name__ == "__main__":
    main()
