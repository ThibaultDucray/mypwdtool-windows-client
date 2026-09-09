@echo off
REM Builds the Windows MSI installer via Compose Desktop's jpackage-based packaging.
REM Must be run ON Windows — jpackage can't cross-build a Windows installer from macOS/Linux
REM (see desktopApp/build.gradle.kts's comment on packageMsi only being registered on Windows).
setlocal
cd /d "%~dp0\.."
call gradlew.bat :desktopApp:packageMsi
endlocal
