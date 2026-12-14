"""Add the PAL kit to an existing US builder without bundling either game's code."""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from stage_builder import HERE, OUT, zip_dir


def main():
    experiment, ndk = map(Path, sys.argv[1:])
    build = experiment / "wiicompiled/android-build"
    if "game_id: RSBP01" not in (build.parent / "projects/brawl/recomp.yml").read_text():
        raise SystemExit("Expected a staged PAL build")
    work = Path(tempfile.mkdtemp(prefix="regions-", dir=experiment)).resolve()
    kit = work / "kit"
    subprocess.run([sys.executable, HERE / "make_kit.py", build, ndk, kit], check=True)
    assets = work / "assets"
    dest = assets / "builder-pal"
    dest.mkdir(parents=True)
    stamp = zip_dir(kit, dest / "kit.zip")
    (dest / "kit.stamp").write_text(stamp + "\n")
    shutil.copyfile(work / "kit.compile-stamp", dest / "compile.stamp")
    shutil.copytree(OUT / "assets/runtime", assets / "runtime-pal",
                    ignore=shutil.ignore_patterns("default-cheats.ini"))
    print(f"Use -Pbuilder -PregionBuilder={assets}")


if __name__ == "__main__":
    main()
