@echo off
setlocal
if not defined JAVA_HOME set "JAVA_HOME=%USERPROFILE%\.jdks\temurin-21.0.10"
call "%~dp0..\gradlew.bat" %*
endlocal
