@echo off
setlocal
py -3 -c "import sys;sys.exit(sys.version_info < (3,11))" >nul 2>&1
if not errorlevel 1 goto launcher
python -c "import sys;sys.exit(sys.version_info < (3,11))" >nul 2>&1
if not errorlevel 1 goto global
echo Python 3.11+ required. See https://www.python.org/downloads/windows/
exit /b 1
:launcher
py -3 -X utf8 -B "%~dp0zipentrydelta.py" %*
exit /b %errorlevel%
:global
python -X utf8 -B "%~dp0zipentrydelta.py" %*
exit /b %errorlevel%
