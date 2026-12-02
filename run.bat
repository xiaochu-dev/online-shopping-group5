@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0" || exit /b 1

set "SHOP_JAR=target\online-shopping-group5.jar"
set "SHOP_JAVA="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "SHOP_JAVA=%JAVA_HOME%\bin\java.exe"
if not defined SHOP_JAVA (
    where java.exe >nul 2>&1
    if errorlevel 1 goto java_error
    set "SHOP_JAVA=java.exe"
)

if /i "%~1"=="--build" goto build
if exist "%SHOP_JAR%" goto start

:build
echo [INFO] Building the executable JAR. Maven may download dependencies on the first run...
if exist "mvnw.cmd" (
    call mvnw.cmd -DskipTests package
) else (
    call mvn -DskipTests package
)
if errorlevel 1 goto build_error
if not exist "%SHOP_JAR%" goto build_error

:start
echo [INFO] Starting the shopping system at http://127.0.0.1:8080
"%SHOP_JAVA%" -jar "%SHOP_JAR%" --server.address=127.0.0.1 --server.port=8080
set "SHOP_EXIT=%ERRORLEVEL%"
if "%SHOP_EXIT%"=="0" exit /b 0
echo [ERROR] The shopping system exited. See the startup error above.
pause
exit /b %SHOP_EXIT%

:java_error
echo [ERROR] Java was not found. Check JAVA_HOME or PATH.
pause
exit /b 1

:build_error
echo [ERROR] Could not build the executable JAR. Check JDK 17, Maven and the network connection.
pause
exit /b 1
