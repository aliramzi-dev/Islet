@echo off
rem JVM check of the Java CRDT join (Merge.java) against sync\vectors.json. Needs a JDK 17 (set JAVA_HOME).
setlocal
cd /d "%~dp0"
set JDK=%JAVA_HOME%\bin
for /r "%USERPROFILE%\.gradle\caches\modules-2\files-2.1\org.json" %%f in (json-*.jar) do set JSONJAR=%%f
if not exist build\merge-test mkdir build\merge-test
"%JDK%\javac" -nowarn -d build\merge-test -cp "%JSONJAR%" src\main\java\com\islet\app\Merge.java src\test\java\com\islet\app\MergeVectors.java || exit /b 1
"%JDK%\java" -cp "build\merge-test;%JSONJAR%" com.islet.app.MergeVectors ..\sync\vectors.json
