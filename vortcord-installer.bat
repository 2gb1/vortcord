@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion
title vortcord Installer
color 0b
echo ==========================================
echo        vortcord - Installer
echo ==========================================
echo.
echo Select Discord version to install vortcord on:
echo   [1] Discord (Stable)
echo   [2] Discord PTB
echo   [3] Discord Canary
echo   [4] All installed versions
echo.
choice /c 1234 /n /m "Choose (1-4): "
set "PICK=%errorlevel%"
echo.

if "%PICK%"=="1" set "TARGETS=Discord"
if "%PICK%"=="2" set "TARGETS=DiscordPTB"
if "%PICK%"=="3" set "TARGETS=DiscordCanary"
if "%PICK%"=="4" set "TARGETS=Discord DiscordPTB DiscordCanary"

:: Close selected Discord processes
echo [*] Closing selected Discord...
for %%D in (%TARGETS%) do (
    taskkill /f /im %%D.exe >nul 2>&1
)
timeout /t 2 /nobreak >nul

:: Prepare vortcord dist directory
set "VEN_DIR=%APPDATA%\vortcord"
set "DIST_DIR=%VEN_DIR%\dist"
if not exist "%DIST_DIR%" mkdir "%DIST_DIR%"

:: Copy only the 4 required mod files if present next to installer, otherwise download from GitHub
set "BASE_URL=https://raw.githubusercontent.com/2gb1/vortcord/main/dist"
if exist "%~dp0dist\patcher.js" (
    echo [*] Copying local vortcord build files...
    for %%F in (patcher.js preload.js renderer.js renderer.css) do (
        if exist "%~dp0dist\%%F" (
            copy /y "%~dp0dist\%%F" "%DIST_DIR%\%%F" >nul
            if errorlevel 1 (
                echo [ERR] Failed to copy %%F.
                pause
                exit /b 1
            )
        )
    )
) else (
    echo [*] Downloading vortcord build files from GitHub...
    for %%F in (patcher.js preload.js renderer.js renderer.css) do (
        echo     - Downloading %%F...
        curl -f -L -s --retry 3 --retry-delay 2 --connect-timeout 15 "%BASE_URL%/%%F" -o "%DIST_DIR%\%%F"
        if errorlevel 1 (
            echo [ERR] Failed to download %%F
            echo       Check your internet connection and try again.
            pause
            exit /b 1
        )
        for %%S in ("%DIST_DIR%\%%F") do (
            if %%~zS LSS 200 (
                echo [ERR] Downloaded %%F appears empty or corrupted.
                del /f /q "%DIST_DIR%\%%F" >nul 2>&1
                pause
                exit /b 1
            )
        )
    )
)

:: Verify patcher.js exists
set "PATCHER_JS=%DIST_DIR%\patcher.js"
if not exist "%PATCHER_JS%" (
    echo [ERR] patcher.js is missing from %DIST_DIR%.
    pause
    exit /b 1
)

:: Patch selected Discord branch(es) by backing up app.asar -> _app.asar and writing real Vencord app.asar
echo [*] Installing vortcord...
set "FOUND=0"
for %%D in (%TARGETS%) do (
    if exist "%LOCALAPPDATA%\%%D" (
        for /d %%A in ("%LOCALAPPDATA%\%%D\app-*") do (
            call :patch_dir "%%A"
        )
    )
)

echo.
if "!FOUND!"=="0" (
    echo [ERR] Selected Discord version was not found in %LOCALAPPDATA%.
    pause
    exit /b 1
)

echo [+] vortcord Installed Successfully.
echo.
choice /c YN /m "Launch Discord now"
if not errorlevel 2 (
    for %%D in (%TARGETS%) do (
        if exist "%LOCALAPPDATA%\%%D\Update.exe" (
            start "" "%LOCALAPPDATA%\%%D\Update.exe" --processStart %%D.exe
        )
    )
)
exit /b 0

:patch_dir
set "R=%~1\resources"
if not exist "%R%\app.asar" if not exist "%R%\_app.asar" goto :eof
if exist "%R%\app" rmdir /s /q "%R%\app"
if not exist "%R%\_app.asar" (
    ren "%R%\app.asar" _app.asar
    if errorlevel 1 (
        echo [ERR] Could not rename app.asar in %~1 - make sure Discord is completely closed.
        goto :eof
    )
)
set "TARGET_ASAR=%R%\app.asar"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$u=[Text.Encoding]::UTF8; $p=$env:PATCHER_JS.Replace('\','\\').Replace('\"','\\\"'); $idx=$u.GetBytes('require(\"'+$p+'\")'); $pkg=$u.GetBytes('{\"name\":\"discord\",\"main\":\"index.js\"}'); $hdr='{\"files\":{\"index.js\":{\"size\":'+$idx.Length+',\"offset\":\"0\"},\"package.json\":{\"size\":'+$pkg.Length+',\"offset\":\"'+$idx.Length+'\"}}}'; $hb=$u.GetBytes($hdr); $pad=(4-($hb.Length%%4))%%4; $pl=$hb.Length+$pad; $ms=New-Object IO.MemoryStream; $bw=New-Object IO.BinaryWriter($ms); $bw.Write([uint32]4); $bw.Write([uint32]($pl+8)); $bw.Write([uint32]($pl+4)); $bw.Write([uint32]$hb.Length); $bw.Write($hb); if($pad -gt 0){$bw.Write((New-Object byte[] $pad))}; $bw.Write($idx); $bw.Write($pkg); [IO.File]::WriteAllBytes($env:TARGET_ASAR,$ms.ToArray()); $bw.Dispose(); $ms.Dispose()"
if errorlevel 1 (
    echo [ERR] Failed to write app.asar in %~1
    if exist "%R%\_app.asar" (
        if not exist "%R%\app.asar" ren "%R%\_app.asar" app.asar
    )
    goto :eof
)
echo [OK] Patched: %~1
set "FOUND=1"
goto :eof
