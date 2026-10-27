@echo off
REM Builds an unsigned MSIX package for Microsoft Store submission (Partner Center signs it
REM during ingestion — this script never needs your Store signing certificate, only the
REM public identity values Partner Center assigned to the reserved "MyPwdTool" app).
REM
REM Requires, once per machine:
REM   - Windows 10 SDK installed (provides makeappx.exe, normally under
REM     C:\Program Files (x86)\Windows Kits\10\bin\<version>\x64\)
REM   - A local desktopApp\msix\msix.env file (git-ignored, create from msix.env.template)
REM     with MSIX_IDENTITY_NAME / MSIX_PUBLISHER / MSIX_PUBLISHER_DISPLAY_NAME copied verbatim
REM     from Partner Center > MyPwdTool > Product management > App identity.
REM
REM Usage: scripts\package-windows-msix.bat [makeappx-dir]
REM   makeappx-dir defaults to the most common SDK install path; pass your own if makeappx.exe
REM   lives elsewhere (check with `where makeappx` after opening a "Developer Command Prompt").

setlocal enabledelayedexpansion
cd /d "%~dp0\.."

set ENV_FILE=desktopApp\msix\msix.env
if not exist "%ENV_FILE%" (
    echo ERROR: %ENV_FILE% not found.
    echo Copy desktopApp\msix\msix.env.template to %ENV_FILE% and fill in the values from
    echo Partner Center ^> MyPwdTool ^> Product management ^> App identity.
    exit /b 1
)
for /f "usebackq tokens=1,* delims==" %%A in ("%ENV_FILE%") do set %%A=%%B

if "%MSIX_IDENTITY_NAME%"=="" (
    echo ERROR: MSIX_IDENTITY_NAME not set in %ENV_FILE%.
    exit /b 1
)
if "%MSIX_PUBLISHER%"=="" (
    echo ERROR: MSIX_PUBLISHER not set in %ENV_FILE%.
    exit /b 1
)
if "%MSIX_PUBLISHER_DISPLAY_NAME%"=="" (
    echo ERROR: MSIX_PUBLISHER_DISPLAY_NAME not set in %ENV_FILE%.
    exit /b 1
)

REM Same appVersion source of truth as build.gradle.kts's MSI packaging — keep the two in sync
REM by hand for now (no cross-file read from a .bat script); MSIX also requires a 4th component,
REM which the Store insists must always be 0 (rejects any submission where it isn't) — so a
REM republish under the same first three version numbers must bump the 3rd component, not the
REM 4th. Confirmed live 2026-09-19: 1.5.0.1 was rejected ("revision autre que le zéro").
set MSIX_VERSION=1.8.1.0

set MAKEAPPX_DIR=%~1
if "%MAKEAPPX_DIR%"=="" set MAKEAPPX_DIR=C:\Program Files (x86)\Windows Kits\10\bin\10.0.17763.0\x64
set MAKEAPPX="%MAKEAPPX_DIR%\makeappx.exe"
if not exist %MAKEAPPX% (
    echo ERROR: makeappx.exe not found at %MAKEAPPX%.
    echo Install the Windows 10/11 SDK, or pass the correct bin\^<version^>\x64 folder as the
    echo first argument to this script.
    exit /b 1
)

echo === Building app image via Compose Desktop ===
call gradlew.bat :desktopApp:createDistributable
if errorlevel 1 exit /b 1

set APP_IMAGE=desktopApp\build\compose\binaries\main\app\MyPwdTool
if not exist "%APP_IMAGE%" (
    echo ERROR: expected app image not found at %APP_IMAGE%.
    exit /b 1
)

echo === Staging MSIX payload ===
set STAGE=desktopApp\build\msix-staging
if exist "%STAGE%" rmdir /s /q "%STAGE%"
mkdir "%STAGE%"
xcopy /e /i /q "%APP_IMAGE%" "%STAGE%" >nul
xcopy /e /i /q desktopApp\msix\Assets "%STAGE%\Assets" >nul

echo === Rendering AppxManifest.xml ===
powershell -NoProfile -Command ^
    "(Get-Content 'desktopApp\msix\AppxManifest.xml.template') " ^
    "-replace '\$\{MSIX_IDENTITY_NAME\}', '%MSIX_IDENTITY_NAME%' " ^
    "-replace '\$\{MSIX_PUBLISHER\}', '%MSIX_PUBLISHER%' " ^
    "-replace '\$\{MSIX_PUBLISHER_DISPLAY_NAME\}', '%MSIX_PUBLISHER_DISPLAY_NAME%' " ^
    "-replace '\$\{MSIX_VERSION\}', '%MSIX_VERSION%' " ^
    "| Set-Content '%STAGE%\AppxManifest.xml' -Encoding UTF8"

echo === Packing MSIX ===
set OUT_DIR=desktopApp\build\compose\binaries\main\msix
if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"
set OUT_FILE=%OUT_DIR%\MyPwdTool-%MSIX_VERSION%.msix
if exist "%OUT_FILE%" del "%OUT_FILE%"
%MAKEAPPX% pack /d "%STAGE%" /p "%OUT_FILE%"
if errorlevel 1 exit /b 1

echo.
echo Built %OUT_FILE%
echo This package is UNSIGNED — Partner Center signs it automatically on Store submission.
echo To sideload-test it locally first, see desktopApp\msix\README.md.
endlocal
