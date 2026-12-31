@echo off
setlocal
set "SCRIPT_DIR=%~dp0"
set "JAR_PATH=%SCRIPT_DIR%..\build\libs\lyntra-cli-1.1.0.jar"
if not exist "%JAR_PATH%" set "JAR_PATH=%SCRIPT_DIR%lyntra-cli-1.1.0.jar"
if not exist "%JAR_PATH%" set "JAR_PATH=%USERPROFILE%\.lyntra\lyntra-cli-1.1.0.jar"
if not exist "%JAR_PATH%" set "JAR_PATH=%SCRIPT_DIR%..\build\libs\lyntra-cli-1.0.0.jar"
if not exist "%JAR_PATH%" (
    echo [lyntra] Compiler JAR not found. Run: gradlew cliJar
    exit /b 1
)
java -jar "%JAR_PATH%" %*
endlocal
