@echo off
chcp 65001 >nul
title StarChord - Windows Music Library Uninstaller
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0windows-easy-uninstall.ps1"
echo.
pause
