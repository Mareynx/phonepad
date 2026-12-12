@echo off
setlocal
title PhonePad DS4 Host

set "ROOT=%~dp0"
if "%ROOT:~-1%"=="\" set "ROOT=%ROOT:~0,-1%"

where python >nul 2>&1
if errorlevel 1 (
    echo [ERROR] Python was not found in PATH.
    pause
    exit /b 1
)

echo.
echo  ==================================================
echo   PHONEPAD // DS4 LOW-LATENCY VIRTUAL CONTROLLER
echo  ==================================================
echo   Dashboard: http://localhost:8080
echo   Press Ctrl+C to stop.
echo  ==================================================
echo.

python "%ROOT%\pc_host\main.py" %*
set "EXIT_CODE=%ERRORLEVEL%"

if not "%EXIT_CODE%"=="0" (
    echo.
    echo [PhonePad exited with code %EXIT_CODE%]
    pause
)
exit /b %EXIT_CODE%
