#!/usr/bin/env sh
# Opens the Android builder (a page in your browser). Needs Python 3.9+.
cd "$(dirname "$0")" || exit 1
for py in python3 python; do
    if command -v "$py" >/dev/null 2>&1 && "$py" -c 'import sys; sys.exit(sys.version_info < (3, 9))'; then
        exec "$py" tools/android-builder/gui.py "$@"
    fi
done
echo "Python 3.9 or newer is needed: install it with your package manager (e.g. sudo apt install python3)." >&2
exit 1
