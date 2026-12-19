@echo off
setlocal
cd /d "%~dp0" || exit /b 1
if not exist "build.gradle.kts" exit /b 1
findstr /c:"Blocks.COBWEB" "src\main\kotlin\com\atsuishio\superbwarfare\block\AntiDroneNetBlock.kt" >nul || exit /b 1
if exist "src\main\kotlin\com\atsuishio\superbwarfare\init\NetSounds.kt" del "src\main\kotlin\com\atsuishio\superbwarfare\init\NetSounds.kt"
if exist "src\main\resources\assets\sbw_net\sounds\land.ogg" del "src\main\resources\assets\sbw_net\sounds\land.ogg"
if exist "src\main\resources\assets\sbw_net\sounds\rip.ogg" del "src\main\resources\assets\sbw_net\sounds\rip.ogg"
if exist "src\main\resources\assets\sbw_net\sounds\rotor.ogg" del "src\main\resources\assets\sbw_net\sounds\rotor.ogg"
if exist "src\main\resources\assets\sbw_net\sounds\rustle.ogg" del "src\main\resources\assets\sbw_net\sounds\rustle.ogg"
if exist "src\main\resources\assets\sbw_net\sounds\tension.ogg" del "src\main\resources\assets\sbw_net\sounds\tension.ogg"
if exist "src\main\resources\assets\sbw_net\sounds.json" del "src\main\resources\assets\sbw_net\sounds.json"
