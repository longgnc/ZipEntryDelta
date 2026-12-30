@echo off
setlocal
call "%~dp0qnd.cmd" demo
set "result=%errorlevel%"
pause
exit /b %result%
