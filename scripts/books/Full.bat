@echo off
call "%~dp0Convert-Books.bat" --mode full %*
exit /b %errorlevel%
