#!/usr/bin/env python3
"""Builds the Android APK from your own copy of Super Smash Bros. Brawl (USA, RSBE01), on Linux or Windows (x86-64).

    python builder.py <disc> [--jobs N] [--accept-android-licenses]

<disc> is a .wbfs (split .wbf1, .wbf2... parts beside it are joined), a plain .iso, or a folder from Dolphin's
"Extract Entire Disc" (the one holding sys/ and files/, or its parent). The easy way is the GUI (gui.py, started by
"Build for Android.cmd" / build-for-android.sh), which runs this.

Everything it needs is downloaded into toolchain/ the first time (about 3 GB): CMake, Ninja, JDK 21, Gradle, .NET 8,
the Android SDK and NDK. Only Python 3.9+ is needed beforehand. The APK goes to dist/BrawlRecompiled-android.apk.
It contains code translated from your disc: it is for you alone.

Lines starting with "@@" are for the GUI: "@@step <n> <total> <title>", "@@progress <done> <total>",
"@@done <apk>", "@@error <message>".
"""
import argparse
import os
import platform
import re
import shutil
import stat
import subprocess
import sys
import tarfile
import time
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
WC = ROOT / "wiicompiled"
TC = ROOT / "toolchain"
LOGS = ROOT / "build-logs"
DIST = ROOT / "dist"
APK = DIST / "BrawlRecompiled-android.apk"
WINDOWS = os.name == "nt"
EXE = ".exe" if WINDOWS else ""
BAT = ".bat" if WINDOWS else ""

CMAKE_VERSION = "4.3.3"
NINJA_VERSION = "1.12.1"
GRADLE_VERSION = "8.12.1"
NDK_VERSION = "27.2.12479018"
ANDROID_PLATFORM = "android-34"
ANDROID_BUILD_TOOLS = "34.0.0"
CMDLINE_TOOLS = "11076708"
DECOMP_COMMIT = "dcab9fdeefc80dea56be0541b2e6d61b612cdf3b"  # doldecomp/brawl: the module link addresses
GAME_ID = b"RSBE01"
STEPS = ["tools", "disc", "modules", "translate", "configure", "compile", "package"]


class BuildError(Exception):
    pass


def say(line):
    print(line, flush=True)


def step(n, title):
    say(f"@@step {n} {len(STEPS)} {title}")
    say(f"\n== {n}/{len(STEPS)} {title}")


# ---------------------------------------------------------------------------------------------------------------
# Helpers

def default_jobs():
    """The CPU count, but no more than 1 per 2 GB of RAM: the translated code needs ~2 GB per compile job."""
    cpus = os.cpu_count() or 1
    ram = 0
    try:
        if WINDOWS:
            import ctypes

            class MemoryStatus(ctypes.Structure):
                _fields_ = [("dwLength", ctypes.c_ulong), ("dwMemoryLoad", ctypes.c_ulong),
                            ("ullTotalPhys", ctypes.c_ulonglong), ("ullAvailPhys", ctypes.c_ulonglong),
                            ("ullTotalPageFile", ctypes.c_ulonglong), ("ullAvailPageFile", ctypes.c_ulonglong),
                            ("ullTotalVirtual", ctypes.c_ulonglong), ("ullAvailVirtual", ctypes.c_ulonglong),
                            ("ullAvailExtendedVirtual", ctypes.c_ulonglong)]
            status = MemoryStatus()
            status.dwLength = ctypes.sizeof(status)
            ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status))
            ram = status.ullTotalPhys
        else:
            with open("/proc/meminfo") as f:
                ram = int(f.readline().split()[1]) * 1024
    except Exception:
        pass
    by_ram = int(ram // (2 << 30)) if ram else cpus
    return max(1, min(cpus, by_ram))


def download(url, dest):
    say(f"downloading {url.rsplit('/', 1)[-1]}")
    dest.parent.mkdir(parents=True, exist_ok=True)
    part = dest.with_name(dest.name + ".part")
    request = urllib.request.Request(url, headers={"User-Agent": "BrawlRecompiled-Android-builder"})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=60) as response, open(part, "wb") as out:
                total = int(response.headers.get("Content-Length") or 0)
                done, last = 0, 0.0
                while True:
                    chunk = response.read(1 << 20)
                    if not chunk:
                        break
                    out.write(chunk)
                    done += len(chunk)
                    if total and time.monotonic() - last > 0.5:
                        say(f"@@progress {done} {total}")
                        last = time.monotonic()
            part.replace(dest)
            return dest
        except OSError as e:
            if attempt == 2:
                raise BuildError(f"download failed: {url}: {e}")
            time.sleep(3)


def unpack(archive, dest):
    """Unpacks a .zip or .tar.gz into dest, keeping the executable bits (zipfile drops them on its own)."""
    dest.mkdir(parents=True, exist_ok=True)
    if archive.name.endswith(".zip"):
        with zipfile.ZipFile(archive) as z:
            for info in z.infolist():
                target = z.extract(info, dest)
                mode = info.external_attr >> 16
                if mode and not WINDOWS:
                    os.chmod(target, mode & 0o7777 or 0o644)
    else:
        with tarfile.open(archive) as t:
            if sys.version_info >= (3, 12):
                t.extractall(dest, filter="tar")
            else:
                t.extractall(dest)
    archive.unlink()


def run(cmd, log, cwd=None, env=None, progress=None):
    """Runs a command with its output going to build-logs/<log>; progress(line) may turn lines into @@progress."""
    LOGS.mkdir(parents=True, exist_ok=True)
    path = LOGS / log
    with open(path, "w", encoding="utf-8", errors="replace") as out:
        out.write("$ " + " ".join(str(c) for c in cmd) + "\n")
        out.flush()
        proc = subprocess.Popen([str(c) for c in cmd], cwd=cwd, env=env, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                                text=True, encoding="utf-8", errors="replace", bufsize=1)
        for line in proc.stdout:
            out.write(line)
            if progress:
                progress(line)
        proc.wait()
    if proc.returncode != 0:
        tail = path.read_text(encoding="utf-8", errors="replace").splitlines()[-25:]
        say("\n".join(tail))
        raise BuildError(f"{cmd[0].name if isinstance(cmd[0], Path) else cmd[0]} failed (see build-logs/{log})")


def chmod_x(path):
    if not WINDOWS and path.exists():
        path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


# ---------------------------------------------------------------------------------------------------------------
# 1. Tools

class Tools:
    pass


def host_os():
    if platform.machine().lower() not in ("x86_64", "amd64"):
        raise BuildError("an x86-64 PC is needed (the Android NDK's tools are x86-64 only)")
    return "windows" if WINDOWS else "linux"


def ensure_python_crypto():
    """A Python that has the cryptography module (to decrypt the disc): this one, or a venv in toolchain/."""
    try:
        import cryptography  # noqa: F401
        return Path(sys.executable)
    except ImportError:
        pass
    venv = TC / "venv"
    py = venv / ("Scripts/python.exe" if WINDOWS else "bin/python")
    if not py.exists():
        say("setting up Python's cryptography module (toolchain/venv)")
        run([sys.executable, "-m", "venv", venv], "venv.log")
    check = subprocess.run([str(py), "-c", "import cryptography"], capture_output=True)
    if check.returncode != 0:
        run([py, "-m", "pip", "install", "--disable-pip-version-check", "cryptography"], "pip.log")
    return py


def ensure_tools(accept_licenses, env_sdk):
    osname = host_os()
    t = Tools()
    TC.mkdir(parents=True, exist_ok=True)

    cmake_dir = TC / f"cmake-{CMAKE_VERSION}-{osname}-x86_64"
    t.cmake = cmake_dir / "bin" / f"cmake{EXE}"
    if not t.cmake.exists():
        ext = "zip" if WINDOWS else "tar.gz"
        a = download(f"https://github.com/Kitware/CMake/releases/download/v{CMAKE_VERSION}/"
                     f"cmake-{CMAKE_VERSION}-{osname}-x86_64.{ext}", TC / f"cmake.{ext}")
        unpack(a, TC)

    t.ninja = TC / "bin" / f"ninja{EXE}"
    if not t.ninja.exists():
        a = download(f"https://github.com/ninja-build/ninja/releases/download/v{NINJA_VERSION}/"
                     f"ninja-{'win' if WINDOWS else 'linux'}.zip", TC / "ninja.zip")
        unpack(a, TC / "bin")
        chmod_x(t.ninja)

    jdks = sorted(TC.glob("jdk-21*"))
    if not jdks:
        ext = "zip" if WINDOWS else "tar.gz"
        a = download(f"https://api.adoptium.net/v3/binary/latest/21/ga/{osname}/x64/jdk/hotspot/normal/eclipse",
                     TC / f"jdk.{ext}")
        unpack(a, TC)
        jdks = sorted(TC.glob("jdk-21*"))
    t.java_home = jdks[-1]

    t.gradle = TC / f"gradle-{GRADLE_VERSION}" / "bin" / f"gradle{BAT}"
    if not t.gradle.exists():
        a = download(f"https://services.gradle.org/distributions/gradle-{GRADLE_VERSION}-bin.zip", TC / "gradle.zip")
        unpack(a, TC)
        chmod_x(t.gradle)

    t.dotnet = TC / "dotnet" / f"dotnet{EXE}"
    if not t.dotnet.exists():
        ext = "zip" if WINDOWS else "tar.gz"
        a = download(f"https://aka.ms/dotnet/8.0/dotnet-sdk-{'win' if WINDOWS else 'linux'}-x64.{ext}",
                     TC / f"dotnet.{ext}")
        unpack(a, TC / "dotnet")

    t.env = dict(os.environ, JAVA_HOME=str(t.java_home), DOTNET_CLI_TELEMETRY_OPTOUT="1",
                 DOTNET_ROLL_FORWARD="Major", DOTNET_NOLOGO="1", DOTNET_ROOT=str(TC / "dotnet"))
    t.env["PATH"] = str(t.java_home / "bin") + os.pathsep + t.env.get("PATH", "")

    def sdk_complete(sdk):
        return (sdk and (sdk / "ndk" / NDK_VERSION / "build/cmake/android.toolchain.cmake").exists()
                and (sdk / "platforms" / ANDROID_PLATFORM).exists()
                and (sdk / "build-tools" / ANDROID_BUILD_TOOLS).exists()
                and (sdk / "platform-tools" / f"adb{EXE}").exists())

    sdk = Path(env_sdk) if env_sdk else None
    if not sdk_complete(sdk):
        sdk = TC / "android-sdk"
    if not sdk_complete(sdk):
        sdkmanager = sdk / "cmdline-tools" / "latest" / "bin" / f"sdkmanager{BAT}"
        if not sdkmanager.exists():
            a = download(f"https://dl.google.com/android/repository/commandlinetools-"
                         f"{'win' if WINDOWS else 'linux'}-{CMDLINE_TOOLS}_latest.zip", TC / "cmdline-tools.zip")
            shutil.rmtree(sdk / "cmdline-tools", ignore_errors=True)
            unpack(a, sdk / "cmdline-tools")
            (sdk / "cmdline-tools" / "cmdline-tools").rename(sdk / "cmdline-tools" / "latest")
            chmod_x(sdkmanager)
        if accept_licenses:
            subprocess.run([str(sdkmanager), f"--sdk_root={sdk}", "--licenses"], env=t.env, input="y\n" * 40,
                           text=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        elif sys.stdin.isatty():
            say("The Android SDK's licenses must be accepted to download the NDK and platform:")
            subprocess.run([str(sdkmanager), f"--sdk_root={sdk}", "--licenses"], env=t.env)
        else:
            raise BuildError("the Android SDK licenses must be accepted (--accept-android-licenses)")
        say("downloading the Android NDK and platform (about 2 GB, a few minutes)")
        run([sdkmanager, f"--sdk_root={sdk}", f"ndk;{NDK_VERSION}", f"platforms;{ANDROID_PLATFORM}",
             f"build-tools;{ANDROID_BUILD_TOOLS}", "platform-tools"], "sdkmanager.log", env=t.env)
        if not sdk_complete(sdk):
            raise BuildError("the Android SDK is incomplete after sdkmanager (see build-logs/sdkmanager.log)")
    t.sdk = sdk
    t.ndk = sdk / "ndk" / NDK_VERSION
    t.adb = sdk / "platform-tools" / f"adb{EXE}"
    t.env.update(ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk), ANDROID_NDK=str(t.ndk))
    t.python = ensure_python_crypto()
    say(f"tools ready (Android SDK: {sdk})")
    return t


# ---------------------------------------------------------------------------------------------------------------
# 2. Disc

def disc_parts(path):
    """A .wbfs and the split parts beside it (.wbf1, .wbf2...), found without glob patterns (the folder name may
    hold brackets, as in 'Super Smash Bros. Brawl [RSBE01]')."""
    parts = [path]
    if path.suffix.lower() == ".wbfs":
        for n in range(1, 10):
            for suffix in (f".wbf{n}", f".WBF{n}"):
                part = path.with_suffix(suffix)
                if part.exists():
                    parts.append(part)
                    break
            else:
                break
    return parts


def extracted_root(folder):
    for candidate in (folder, folder / "DATA"):
        if (candidate / "sys" / "main.dol").exists() and (candidate / "files" / "module").is_dir():
            return candidate
    return None


def game_id(path):
    """The game ID of a disc image or extracted folder, or None."""
    try:
        if path.is_dir():
            root = extracted_root(path)
            return (root / "sys" / "boot.bin").read_bytes()[:6] if root else None
        with open(path, "rb") as f:
            head = f.read(0x206)
        if head[:4] == b"WBFS":
            return head[0x200:0x206]
        return head[:6]
    except OSError:
        return None


def prepare_disc(disc, tools):
    data = ROOT / "Disc" / "DATA"
    if disc.is_dir():
        src = extracted_root(disc)
        if not src:
            raise BuildError(f"{disc} is not an extracted Wii disc (no sys/main.dol and files/module in it)")
    else:
        stamp = ROOT / "Disc" / "source.txt"
        key = f"{disc}|{disc.stat().st_size}|{int(disc.stat().st_mtime)}"
        if (data / "sys" / "main.dol").exists() and stamp.exists() and stamp.read_text() == key:
            say("already extracted")
        else:
            image = disc
            parts = disc_parts(disc)
            if len(parts) > 1:
                image = ROOT / "Disc" / "joined.wbfs"
                say(f"joining {len(parts)} parts of the image")
                image.parent.mkdir(parents=True, exist_ok=True)
                with open(image, "wb") as out:
                    for part in parts:
                        with open(part, "rb") as f:
                            shutil.copyfileobj(f, out, 16 << 20)
            shutil.rmtree(data, ignore_errors=True)
            say("extracting the disc (a few minutes)")
            try:
                run([tools.python, ROOT / "tools" / "extract_wbfs.py", image, data], "extract.log")
            finally:
                if image != disc:
                    image.unlink(missing_ok=True)
            stamp.write_text(key)
        src = data
    gid = (src / "sys" / "boot.bin").read_bytes()[:6]
    if gid != GAME_ID:
        raise BuildError(f"this is not Super Smash Bros. Brawl (USA): game ID {gid!r}, RSBE01 is needed")
    (ROOT / "game").mkdir(exist_ok=True)
    shutil.copyfile(src / "sys" / "main.dol", ROOT / "game" / "main.dol")
    say(f"disc ready: {src}")
    return src


# ---------------------------------------------------------------------------------------------------------------
# 3-7

def build_modules(data, tools):
    decomp = ROOT / "extras" / "brawl-decomp"
    marker = decomp / ".commit"
    if not (marker.exists() and marker.read_text().strip() == DECOMP_COMMIT):
        a = download(f"https://codeload.github.com/doldecomp/brawl/zip/{DECOMP_COMMIT}", ROOT / "extras" / "decomp.zip")
        shutil.rmtree(decomp, ignore_errors=True)
        unpack(a, ROOT / "extras")
        (ROOT / "extras" / f"brawl-{DECOMP_COMMIT}").rename(decomp)
        marker.write_text(DECOMP_COMMIT)
    run([tools.python, WC / "projects/brawl/tools/build_modules.py", data / "files" / "module",
         decomp / "config" / "RSBE01_02", ROOT / "game" / "brawl_modules.rel", WC, ROOT / "game" / "main.dol"],
        "modules.log")
    say("modules linked")


def translate(tools, jobs):
    run([tools.dotnet, "build", "-c", "Release", WC / "translator/src/Translator.Cli/Translator.Cli.csproj"],
        "translator-build.log", env=tools.env)
    cli = WC / "translator/src/Translator.Cli/bin/Release/net8.0/Translator.Cli.dll"
    project = "projects/brawl/recomp.yml"
    run([tools.dotnet, cli, "translate-recursive", "0x8000403C", "--project", project,
         "--outdir", "generated/functions", "--output-metadata", "generated/base_translation_output.json",
         "--production-source-bundle", "generated/base_translation_sources.bin", "--no-function-files",
         "--no-state-free-abi", "--data-in-text", "projects/brawl/resident_data_ranges.txt", "--prune-stale",
         "--threads", str(jobs)], "translate.log", cwd=WC, env=tools.env)
    run([tools.dotnet, cli, "generate-data-init", "--project", project], "data-init.log", cwd=WC, env=tools.env)
    run([tools.dotnet, cli, "emit-build-shards", "--project", project,
         "--base-metadata", "generated/base_translation_output.json", "--base-functions-dir", "generated/functions",
         "--native-source-dir", "runtime/src", "--out", "generated/build_shards", "--base-shards", "600"],
        "shards.log", cwd=WC, env=tools.env)
    say("translated")


def cmake_path(p):
    return str(p).replace("\\", "/")


def configure(tools, jobs):
    build = WC / "android-build"
    args = [tools.cmake, "-S", WC / "runtime", "-B", build, "-G", "Ninja",
            f"-DCMAKE_MAKE_PROGRAM={cmake_path(tools.ninja)}",
            f"-DCMAKE_TOOLCHAIN_FILE={cmake_path(tools.ndk / 'build/cmake/android.toolchain.cmake')}",
            "-DANDROID_ABI=arm64-v8a", "-DANDROID_PLATFORM=android-30", "-DCMAKE_BUILD_TYPE=Release",
            f"-DMKW_TRANSLATED_COMPILE_JOBS={jobs}", "-DCMAKE_POLICY_VERSION_MINIMUM=3.5",
            "-DAURORA_DAWN_PROVIDER=package"]
    run(args, "android-configure.log", env=tools.env)
    # The prebuilt Dawn package names the NDK's libraries by the path on the machine that built it: plain names.
    dawn = build / "_deps/dawn_prebuilt-src/lib/cmake/Dawn/DawnTargets.cmake"
    if dawn.exists():
        text = dawn.read_text()
        fixed = re.sub(r"/usr/local/lib/android/sdk/ndk/[^;\"]*/lib([a-z_0-9]+)\.so", r"\1", text)
        if fixed != text:
            dawn.write_text(fixed)
            run(args, "android-configure-2.log", env=tools.env)
    return build


def compile_native(tools, build, jobs):
    pattern = re.compile(r"^\[(\d+)/(\d+)\]")

    def progress(line):
        m = pattern.match(line)
        if m:
            say(f"@@progress {m.group(1)} {m.group(2)}")
    run([tools.cmake, "--build", build, "--target", "WiiCompiled", "--parallel", str(jobs)],
        "android-compile.log", env=tools.env, progress=progress)

    # Stage for Gradle: stripped native libraries and the runtime's data files.
    native = WC / "android" / "native"
    strip = tools.ndk / f"toolchains/llvm/prebuilt/{'windows' if WINDOWS else 'linux'}-x86_64/bin/llvm-strip{EXE}"
    shutil.rmtree(native, ignore_errors=True)
    libs = native / "jniLibs" / "arm64-v8a"
    assets = native / "assets" / "runtime"
    libs.mkdir(parents=True)
    assets.mkdir(parents=True)
    run([strip, "--strip-unneeded", "-o", libs / "libmain.so", build / "libmain.so"], "strip.log")
    png = build / "_deps/png-build/libpng16.so"
    if png.exists():  # libmain.so links libpng as a shared library, which Android doesn't have
        run([strip, "--strip-unneeded", "-o", libs / "libpng16.so", png], "strip-png.log")
    for name in ("dsp_coef.bin", "cacert.pem"):
        shutil.copyfile(build / name, assets / name)
    if (build / "wii_bootstrap").is_dir():
        shutil.copytree(build / "wii_bootstrap", assets / "wii_bootstrap")
    shutil.copyfile(ROOT / "tools" / "cheats-RSBE01.ini", assets / "default-cheats.ini")
    say("compiled")


def package(tools):
    android = WC / "android"
    (android / "local.properties").write_text("sdk.dir=" + cmake_path(tools.sdk) + "\n")
    run([tools.gradle, "--no-daemon", "-q", "assembleRelease", "-PpersonalBuild"], "gradle.log", cwd=android, env=tools.env)
    DIST.mkdir(exist_ok=True)
    shutil.copyfile(android / "app/build/outputs/apk/release/app-release.apk", APK)


def build(disc, jobs, accept_licenses):
    disc = Path(disc).expanduser().resolve()
    if not disc.exists():
        raise BuildError(f"not found: {disc}")
    if WINDOWS and len(str(ROOT)) > 40:
        say(f"warning: {ROOT} is a long path; if the build fails on long file names, move the folder to e.g. C:\\BrawlAndroid")
    say(f"building from {disc} with {jobs} jobs")
    step(1, "Download the build tools (first time only)")
    tools = ensure_tools(accept_licenses, os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT"))
    step(2, "Read your disc")
    data = prepare_disc(disc, tools)
    step(3, "Link the game's modules")
    build_modules(data, tools)
    step(4, "Translate the game's code")
    translate(tools, jobs)
    step(5, "Configure")
    build_dir = configure(tools, jobs)
    step(6, f"Compile (the long part: about an hour of CPU time, {jobs} jobs)")
    compile_native(tools, build_dir, jobs)
    step(7, "Package the APK")
    package(tools)
    say(f"\nDone: {APK}")
    say(f"Install: {tools.adb} install -r \"{APK}\"")
    say("On first start the app asks for the game's files: copy the extracted disc folder (Disc/DATA here), "
        "or a zip of it, to the device and pick it.")
    say("This APK contains code translated from your disc: keep it to yourself.")
    say(f"@@done {APK}")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("disc", help=".wbfs, .iso, or an extracted disc folder")
    parser.add_argument("--jobs", type=int, default=default_jobs(), help="parallel compile jobs (~2 GB RAM each)")
    parser.add_argument("--accept-android-licenses", action="store_true",
                        help="accept the Android SDK licenses without the interactive prompt")
    a = parser.parse_args()
    try:
        build(a.disc, max(1, a.jobs), a.accept_android_licenses)
    except BuildError as e:
        say(f"\nerror: {e}")
        say(f"@@error {e}")
        sys.exit(1)
    except KeyboardInterrupt:
        say("@@error cancelled")
        sys.exit(130)


if __name__ == "__main__":
    main()
