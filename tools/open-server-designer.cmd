@echo off
setlocal
set "FORM=server"
if /i "%~1"=="detail" set "FORM=server-detail"
if /i "%~1"=="settings" set "FORM=server-settings"
set "PAGE=%~dp0..\src\main\resources\io\pclnt\ui\%FORM%.fxml"
if not exist "%PAGE%" (
    echo Missing template: "%PAGE%"
    exit /b 1
)
set "DESIGNER=%SCENE_BUILDER_EXE%"
if not defined DESIGNER for %%F in (
    "%~d0\PCL-NT-Tools\SceneBuilder\SceneBuilder.exe"
    "%LOCALAPPDATA%\SceneBuilder\SceneBuilder.exe"
    "%ProgramFiles%\SceneBuilder\SceneBuilder.exe"
) do if not defined DESIGNER if exist "%%~fF" set "DESIGNER=%%~fF"
if not exist "%DESIGNER%" (
    echo Scene Builder not found. Set SCENE_BUILDER_EXE to the full path of SceneBuilder.exe.
    exit /b 1
)
set "TEMP=%~dp0..\target\scene-builder-temp"
if not exist "%TEMP%" mkdir "%TEMP%" || exit /b 1
set "TMP=%TEMP%"
rem Prepend the translations only for the matching portable Scene Builder runtime.
if /i "%~1"=="en" goto original
for %%F in ("%DESIGNER%") do set "SB=%%~dpF"
set "ZH=%~dp0scene-builder-zh"
if not exist "%ZH%\com\oracle\javafx\scenebuilder\app\i18n\SceneBuilderApp_zh_CN.properties" goto original
if not exist "%SB%runtime\bin\javaw.exe" goto original
if not exist "%SB%app\scenebuilder-21.0.0-all.jar" goto original
start "" /D "%SB%." "%SB%runtime\bin\javaw.exe" -Duser.language=zh -Duser.country=CN ^
    -Djpackage.app-version=21.0.0 --add-opens=javafx.fxml/javafx.fxml=ALL-UNNAMED ^
    "-Djava.library.path=%SB%runtime\bin;%SB%runtime\lib" "-Djava.io.tmpdir=%TEMP%" ^
    -cp "%ZH%;%SB%app\scenebuilder-21.0.0-all.jar;%SB%app\scenebuilder-21.0.0-SNAPSHOT-all.jar" ^
    com.oracle.javafx.scenebuilder.app.SceneBuilderApp "%PAGE%"
exit /b %ERRORLEVEL%

:original
for %%F in ("%DESIGNER%") do start "" /D "%%~dpF" "%%~fF" "%PAGE%"
