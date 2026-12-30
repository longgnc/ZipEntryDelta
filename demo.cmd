@echo off
setlocal
call "%~dp0zipentrydelta.cmd" demo
set "result=%errorlevel%"
pause
exit /b %result%
