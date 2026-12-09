@echo off
rem Build + install Binge Pilot on the Shield. Options: see scripts\install.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\install.ps1" %*
