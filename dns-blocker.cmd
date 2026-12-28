@echo off
setlocal
rem Szuka Javy 25, bo polecenie "java" moze wskazywac starsza wersje.
set "JAVA_EXE="
if defined JAVA_HOME findstr /r /b "JAVA_VERSION=.25" "%JAVA_HOME%\release" >nul 2>&1 && set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if not defined JAVA_EXE for /d %%D in ("%ProgramFiles%\Eclipse Adoptium\jdk-25*") do set "JAVA_EXE=%%D\bin\java.exe"
if not defined JAVA_EXE (
  echo Nie znaleziono Javy 25. Zainstaluj JDK 25 albo ustaw JAVA_HOME. 1>&2
  exit /b 1
)
if not exist "%~dp0target\dns-blocker.jar" (
  echo Najpierw zbuduj program: mvnw.cmd package 1>&2
  exit /b 1
)
"%JAVA_EXE%" "-Ddnsblocker.data=%~dp0data" -jar "%~dp0target\dns-blocker.jar" %*
