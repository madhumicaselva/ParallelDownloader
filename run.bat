@echo off
setlocal enabledelayedexpansion

cd /d "%~dp0"

where java >nul 2>nul
if errorlevel 1 (
    echo [ERROR] Java 17 or newer was not found on PATH.
    echo Install JDK 17+ ^(e.g., https://adoptium.net^) and try again.
    pause
    exit /b 1
)

for /f "tokens=3" %%v in ('java -version 2^>^&1 ^| findstr /i "version"') do (
    set "RAW_VER=%%~v"
)
for /f "tokens=1,2 delims=.-" %%a in ("%RAW_VER%") do (
    if "%%a"=="1" (
        set "MAJOR_VER=%%b"
    ) else (
        set "MAJOR_VER=%%a"
    )
)

if defined MAJOR_VER (
    if %MAJOR_VER% LSS 17 (
        echo [ERROR] Detected Java %RAW_VER%, but Mini IDM requires JDK 17 or newer.
        echo Make sure JDK 17+ appears before older JREs on your PATH or set JAVA_HOME.
        pause
        exit /b 1
    )
)

if not defined JAVA_HOME (
    for /f "tokens=2 delims==" %%h in ('java -XshowSettings:properties -version 2^>^&1 ^| findstr /c:"java.home ="') do (
        set "DETECTED_HOME=%%h"
    )
    if defined DETECTED_HOME (
        for /f "tokens=* delims= " %%t in ("!DETECTED_HOME!") do set "JAVA_HOME=%%t"
    )
)

if exist "target\mini-idm-1.0.0.jar" (
    echo Launching packaged Mini IDM...
    java -jar "target\mini-idm-1.0.0.jar"
    exit /b %errorlevel%
)

echo Building and launching Mini IDM via Maven Wrapper...
call mvnw.cmd javafx:run
exit /b %errorlevel%
