@echo off
setlocal
set "GRADLE_VERSION=8.8"
set "GRADLE_HOME=%USERPROFILE%\.gradle\bootstrap\gradle-%GRADLE_VERSION%"
if not exist "%GRADLE_HOME%\bin\gradle.bat" (
  echo Downloading Gradle %GRADLE_VERSION%...
  powershell -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference='Stop'; $d=Join-Path $env:USERPROFILE '.gradle\bootstrap'; New-Item -ItemType Directory -Force -Path $d ^| Out-Null; $z=Join-Path $d 'gradle-%GRADLE_VERSION%-bin.zip'; Invoke-WebRequest 'https://services.gradle.org/distributions/gradle-%GRADLE_VERSION%-bin.zip' -OutFile $z; Expand-Archive -Force $z $d"
  if errorlevel 1 (
    echo Gradle download failed. Check your internet connection.
    exit /b 1
  )
)
call "%GRADLE_HOME%\bin\gradle.bat" %*
