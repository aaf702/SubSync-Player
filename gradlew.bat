@echo off
setlocal
set "GRADLE_VERSION=8.13"
set "DIST_ROOT=%USERPROFILE%\.gradle\subsync-wrapper"
set "DIST_DIR=%DIST_ROOT%\gradle-%GRADLE_VERSION%"

if not exist "%DIST_DIR%\bin\gradle.bat" (
    echo Downloading Gradle %GRADLE_VERSION% for this project...
    if not exist "%DIST_ROOT%" mkdir "%DIST_ROOT%"
    powershell -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference='Stop'; $zip=Join-Path $env:USERPROFILE '.gradle\subsync-wrapper\gradle-8.13-bin.zip'; Invoke-WebRequest -Uri 'https://services.gradle.org/distributions/gradle-8.13-bin.zip' -OutFile $zip; Expand-Archive -LiteralPath $zip -DestinationPath (Join-Path $env:USERPROFILE '.gradle\subsync-wrapper') -Force"
    if errorlevel 1 exit /b %errorlevel%
)

call "%DIST_DIR%\bin\gradle.bat" %*
exit /b %errorlevel%
