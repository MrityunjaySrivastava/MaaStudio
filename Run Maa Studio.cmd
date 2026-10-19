@echo off
setlocal
title Run Maa Studio
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\Run-MaaStudio.ps1" %*
if errorlevel 1 echo Maa Studio could not start. Read the message above.
echo.
pause
