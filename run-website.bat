@echo off
setlocal
cd /d "%~dp0"
set "PORT=8081"

if defined JAVA_HOME (
  set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
  set "JAVAC_EXE=%JAVA_HOME%\bin\javac.exe"
) else if exist "%ProgramFiles%\Java\jdk-21.0.12.1\bin\java.exe" (
  set "JAVA_EXE=%ProgramFiles%\Java\jdk-21.0.12.1\bin\java.exe"
  set "JAVAC_EXE=%ProgramFiles%\Java\jdk-21.0.12.1\bin\javac.exe"
) else (
  set "JAVA_EXE=java"
  set "JAVAC_EXE=javac"
)

if not exist out mkdir out
"%JAVAC_EXE%" --add-modules jdk.httpserver -d out src\main\java\com\expensesplitter\ExpenseSplitter.java src\main\java\com\expensesplitter\WebApp.java
if errorlevel 1 (
  echo.
  echo Could not compile SettleMate. Install JDK 17 or newer, then try again.
  pause
  exit /b 1
)

echo.
echo SettleMate is starting. Keep this window open while using the website.
echo Open http://localhost:8081 in your browser.
echo Close this window to stop the website.
echo.
"%JAVA_EXE%" --add-modules jdk.httpserver -cp out com.expensesplitter.WebApp
pause
