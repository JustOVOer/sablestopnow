@echo off
rem ============================================================
rem  SableStopNow - build and run the NeoForge 1.21.1 client
rem  Usage:
rem     run-client.bat            compile + start client
rem     run-client.bat compile    compile only
rem     run-client.bat check      only check the Java setup
rem  Put this file in the project root (next to gradlew.bat).
rem ============================================================
setlocal EnableExtensions
cd /d "%~dp0"
title SableStopNow - NeoForge 1.21.1 Client

echo ============================================================
echo  SableStopNow  -  build + run client (NeoForge 1.21.1)
echo  Project: %CD%
echo ============================================================
echo.

if not exist "gradlew.bat" (
    echo [ERROR] gradlew.bat not found. Put this script in the project root.
    goto :fail
)

rem ---------- locate Java ----------
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" (
    set "PATH=%JAVA_HOME%\bin;%PATH%"
    echo [INFO] Using JAVA_HOME=%JAVA_HOME%
)
where java >nul 2>nul
if errorlevel 1 (
    echo [ERROR] java not found.
    echo         Install JDK 21 and set JAVA_HOME ^(or add java to PATH^).
    goto :fail
)
set "JAVA_VER="
for /f "tokens=3" %%v in ('java -version 2^>^&1 ^| findstr /i "version"') do set "JAVA_VER=%%~v"
set "JAVA_MAJOR="
if defined JAVA_VER for /f "tokens=1 delims=." %%m in ('echo %JAVA_VER%') do set "JAVA_MAJOR=%%m"
if defined JAVA_VER echo [INFO] Java version: %JAVA_VER%
if not "%JAVA_MAJOR%"=="21" if not "%JAVA_MAJOR%"=="25" if defined JAVA_VER (
    echo [WARN] Java major version is %JAVA_MAJOR%; this project targets JDK 21 ^(JDK 25 also works^).
)
if not defined JAVA_VER (
    echo [WARN] Could not parse "java -version"; trying to build anyway.
)

set "MODE=%~1"
if /i "%MODE%"=="check" goto :ok
if /i "%MODE%"=="compile" goto :compile
if /i "%MODE%"=="build" goto :compile

rem ---------- compile ----------
:compile
echo.
echo [1/2] Compiling ...
echo       First run may download NeoForge/Gradle dependencies. Please wait...
call gradlew.bat --console=plain classes
if errorlevel 1 (
    echo [ERROR] Compilation failed. See the Gradle output above.
    goto :fail
)
if /i "%MODE%"=="compile" goto :ok
if /i "%MODE%"=="build" goto :ok

rem ---------- run client ----------
echo.
echo [2/2] Starting the client ...
echo       Close the game window to stop. Game log: run\logs\latest.log
call gradlew.bat --console=plain runClient
set "RC=%ERRORLEVEL%"
if not "%RC%"=="0" (
    echo [ERROR] Client exited with code %RC%.
    goto :fail
)

:ok
echo.
echo [DONE] Finished.
echo.
if "%MODE%"=="" if /i not "%~2"=="nopause" pause
exit /b 0

:fail
echo.
if /i not "%~2"=="nopause" pause
exit /b 1
