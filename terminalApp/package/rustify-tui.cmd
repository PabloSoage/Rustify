@echo off
setlocal
rem Accents, both ways: what is typed and what is written are UTF-8 while it runs.
for /f "tokens=2 delims=:." %%p in ('chcp') do set "before=%%p"
chcp 65001 >nul
rem What the core and the sound driver say would land on the drawn screen.
if "%~1"=="" (call :rustify 2>nul) else call :rustify %*
set "code=%errorlevel%"
chcp %before% >nul
exit /b %code%

:rustify
"%~dp0runtime\bin\java.exe" -XX:+UseSerialGC -Xms16m -Xmx512m -XX:TieredStopAtLevel=1 -Djava.awt.headless=true -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 --enable-native-access=ALL-UNNAMED -Dcompose.application.resources.dir="%~dp0core" -Drustify.version=@version@ -cp "%~dp0lib\*" com.varuna.rustify.terminal.MainKt %*
exit /b %errorlevel%
