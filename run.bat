@echo off
setlocal

rem Load local .env when present (lines starting with # are skipped; never commit real values)
if exist ".env" for /f "usebackq tokens=1,* delims==" %%A in (`findstr /r /v "^#" ".env"`) do set "%%A=%%B"

cd /d "%~dp0"

rem Toolchain is not pinned to this machine: use JAVA_HOME / MVN when set, else PATH.
rem To pin explicitly, set JAVA_HOME (JDK 21) and MVN (mvn.cmd) before running this script.
if not defined JAVA_HOME echo [hint] JAVA_HOME is not set; JDK 21 is required (PATH java will be used).
if not defined MVN set "MVN=mvn"

echo === Starting ypbin-admin on port 8080 ===
if /I "%MVN%"=="mvn" (
    call mvn -f ypbin-admin-server/pom.xml spring-boot:run
) else (
    call "%MVN%" -f ypbin-admin-server/pom.xml spring-boot:run
)
if errorlevel 1 echo [error] Startup failed; see the log above.
pause