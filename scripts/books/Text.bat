@echo off
call "%~dp0Convert-Books.bat" --mode text %*
exit /b %errorlevel%
