@echo off
setlocal
chcp 65001 >nul
pushd "%~dp0" || exit /b 1
where py >nul 2>&1
if errorlevel 1 (
    python -X utf8 launch.py %*
) else (
    py -3 -X utf8 launch.py %*
)
set "result=%errorlevel%"
if not "%result%"=="0" echo Conversion failed. Check LOGS\conversion.log and the message above.
popd
if not defined ODL_NO_PAUSE pause
exit /b %result%
