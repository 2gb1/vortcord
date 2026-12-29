@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion
title vortcord Uninstaller
color 0c

echo ========================================================
echo           vortcord - Uninstaller
echo ========================================================
echo.
echo This will remove vortcord / Vencord from Discord
echo and restore the original Discord files.
echo Your Discord account and messages are not affected.
echo.
choice /c YN /m "Continue"
if errorlevel 2 exit /b

echo.
echo [*] Closing Discord...
taskkill /f /im Discord.exe >nul 2>&1
taskkill /f /im DiscordPTB.exe >nul 2>&1
taskkill /f /im DiscordCanary.exe >nul 2>&1
timeout /t 2 /nobreak >nul

set "found=0"

for %%D in (Discord DiscordPTB DiscordCanary) do (
    if exist "%LOCALAPPDATA%\%%D" (
        for /d %%A in ("%LOCALAPPDATA%\%%D\app-*") do (
            set "R=%%A\resources"
            if exist "!R!\app" (
                rmdir /s /q "!R!\app"
                echo [OK] Removed vortcord from: %%A
                set "found=1"
            )
            if exist "!R!\_app.asar" (
                if exist "!R!\app.asar" del /f /q "!R!\app.asar"
                ren "!R!\_app.asar" app.asar
                echo [OK] Restored original app.asar: %%A
                set "found=1"
            )
        )
    )
)

echo.
if exist "%APPDATA%\vortcord\dist" (
    choice /c YN /m "Also remove cached vortcord mod files (%APPDATA%\vortcord\dist)"
    if not errorlevel 2 (
        rmdir /s /q "%APPDATA%\vortcord\dist"
        echo [OK] Removed cached vortcord dist files.
    )
)

echo.
if "!found!"=="0" (
    echo [i] No modified Discord install was found.
) else (
    echo [OK] Done. Open Discord normally.
)
echo.
pause
