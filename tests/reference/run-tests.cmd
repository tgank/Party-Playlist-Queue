@echo off
cd /d "%~dp0"
if not exist build mkdir build
java -m jdk.compiler/com.sun.tools.javac.Main --release 17 -d build src\party\PartyCore.java test\party\WhiteBoxTests.java
if errorlevel 1 exit /b 1
java -cp build party.WhiteBoxTests
exit /b %errorlevel%
