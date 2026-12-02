@echo off
rem Opens the Android builder (a page in your browser). Needs Python 3.9+; offers to install it if it's missing.
setlocal
cd /d "%~dp0"
set "PY="
where py >nul 2>nul && set "PY=py -3"
if not defined PY where python >nul 2>nul && python -c "import sys; sys.exit(sys.version_info < (3, 9))" >nul 2>nul && set "PY=python"
if not defined PY (
    echo Python 3 is needed to run the builder.
    where winget >nul 2>nul || (
        echo Install it from https://www.python.org/downloads/ ^(tick "Add python.exe to PATH"^), then run this again.
        start https://www.python.org/downloads/
        pause
        exit /b 1
    )
    choice /m "Install Python 3.12 now with winget"
    if errorlevel 2 exit /b 1
    winget install -e --id Python.Python.3.12 --accept-package-agreements --accept-source-agreements
    echo.
    echo Python is installed. Close this window and run "Build for Android" again.
    pause
    exit /b 0
)
%PY% "tools\android-builder\gui.py"
if errorlevel 1 pause
