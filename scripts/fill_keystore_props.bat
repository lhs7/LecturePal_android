@echo off
REM Fill the password + alias into keystore.properties (repo root) in one go.
REM Runs PowerShell with -ExecutionPolicy Bypass for this process only, so the
REM current user's RemoteSigned policy does not block the .ps1 file. The password
REM is read with Read-Host -AsSecureString and is never echoed or saved to history.
REM NOTE: keep this file ASCII-only. Chinese REM comments get mangled by the
REM console codepage (a UTF-8 byte sequence swallowed a line break under GBK and
REM cmd tried to run the comment as a command). See docs/RELEASING.md.
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0fill_keystore_props.ps1"
echo.
pause
