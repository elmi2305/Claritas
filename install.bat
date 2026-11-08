@echo off
setlocal
if not defined GRADLE_USER_HOME set "GRADLE_USER_HOME=%~dp0..\.gradle-cache"
set MAPPINGS_VERSION=1.0.3
cd /d "%~dp0"
if exist "build_BTW\BTW_dev" rd /s /q "build_BTW\BTW_dev"
if exist "build_BTW\tmp\BTW_dev" rd /s /q "build_BTW\tmp\BTW_dev"
call gradlew.bat --no-daemon downloadAssets
if errorlevel 1 exit /b 1
echo Please wait...
mkdir build_BTW\BTW_dev
if not exist custom_mappings mkdir custom_mappings
mkdir build_BTW\tmp\BTW_dev
call gradlew.bat --no-daemon copyBtwJar
if errorlevel 1 exit /b 1
echo Please wait...
%SystemRoot%\System32\tar.exe -xf build_BTW/tmp/BTW_dev/BTW-CE-mappings.jar -C custom_mappings
if errorlevel 1 exit /b 1
if exist "%GRADLE_USER_HOME%\caches\fabric-loom\1.6.4\minecraft-merged-intermediary.jar" del "%GRADLE_USER_HOME%\caches\fabric-loom\1.6.4\minecraft-merged-intermediary.jar"
java -jar build_BTW/tmp/BTW_dev/tiny-remapper.jar "%GRADLE_USER_HOME%/caches/fabric-loom/1.6.4/minecraft-merged.jar" "%GRADLE_USER_HOME%/caches/fabric-loom/1.6.4/minecraft-merged-intermediary.jar" "%GRADLE_USER_HOME%/caches/fabric-loom/1.6.4/intermediary-v2.tiny" official intermediary >nul
if errorlevel 1 exit /b 1
java -jar build_BTW/tmp/BTW_dev/tiny-remapper.jar "build_BTW/tmp/BTW_dev/BTW-CE-Intermediary.jar" "build_BTW/BTW_dev/BTW-CE-Intermediary.jar" custom_mappings/mappings/mappings.tiny intermediary named "%GRADLE_USER_HOME%/caches/fabric-loom/1.6.4/minecraft-merged-intermediary.jar" >nul
if errorlevel 1 exit /b 1
%SystemRoot%\System32\tar.exe -xf "%GRADLE_USER_HOME%/caches/fabric-loom/minecraftMaven/net/minecraft/minecraft-merged/1.6.4-btw.community.mappings.1_6_4.%MAPPINGS_VERSION%-v2/minecraft-merged-1.6.4-btw.community.mappings.1_6_4.%MAPPINGS_VERSION%-v2.jar" -C build_BTW/BTW_dev
if errorlevel 1 exit /b 1
%SystemRoot%\System32\tar.exe -xf "build_BTW/BTW_dev/BTW-CE-Intermediary.jar" -C build_BTW/BTW_dev
if errorlevel 1 exit /b 1
del build_BTW\BTW_dev\BTW-CE-Intermediary.jar
cd build_BTW\BTW_dev
%SystemRoot%\System32\tar.exe -a -cf ../BTW_dev.zip *
if errorlevel 1 exit /b 1
cd ..
rd /s /q "BTW_dev"
mkdir "BTW_dev"
move BTW_dev.zip BTW_dev\BTW_dev.zip
cd ..
move build_BTW\tmp\BTW_dev\BTW-CE-Intermediary-javadoc.jar build_BTW\BTW_dev\BTW_dev-javadoc.jar
rd /s /q "build_BTW\tmp\BTW_dev"
echo Done!
if not defined CI pause
