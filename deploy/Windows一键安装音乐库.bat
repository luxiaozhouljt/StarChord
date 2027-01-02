@echo off
chcp 65001 >nul
title StarChord - Windows Music Library Installer
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0windows-easy-install.ps1"
echo.
pause
