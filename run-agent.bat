@echo off
setlocal
set "PSModulePath=%SystemRoot%\System32\WindowsPowerShell\v1.0\Modules"
cd /d "%~dp0" || exit /b 1
powershell.exe -NoProfile -File "%~dp0scripts\agent.ps1" -Action start
if errorlevel 1 pause
