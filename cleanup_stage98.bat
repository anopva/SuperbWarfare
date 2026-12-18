@echo off
setlocal
cd /d "%~dp0"
set "dir=src\main\resources\assets\superbwarfare\sounds"
if not exist "%dir%\interceptor_spinup.ogg" (
 echo Place this script beside the mod project's src folder.
 exit /b 1
)
if exist "%dir%\interceptor_draw.ogg" (
  certutil -hashfile "%dir%\interceptor_draw.ogg" SHA256 | findstr /i /c:"9258f8d3ac8465975c3ac4e8e729e230253abf768b01648456dab3f468f09ab4" >nul
  if not errorlevel 1 del "%dir%\interceptor_draw.ogg"
)
if exist "%dir%\interceptor_aim_in.ogg" (
  certutil -hashfile "%dir%\interceptor_aim_in.ogg" SHA256 | findstr /i /c:"4942f6712373645119aa20245dc7b5619d457c9cc45c69c130023d6a16a5ac14" >nul
  if not errorlevel 1 del "%dir%\interceptor_aim_in.ogg"
)
if exist "%dir%\interceptor_aim_out.ogg" (
  certutil -hashfile "%dir%\interceptor_aim_out.ogg" SHA256 | findstr /i /c:"24557affc267f2596fe823d48e1a376293b48ead5a73945317550d4fecc52b15" >nul
  if not errorlevel 1 del "%dir%\interceptor_aim_out.ogg"
)
endlocal
