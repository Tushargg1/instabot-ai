@echo off
title Instagram Worker One-Time Login
echo ============================================================
echo   Instagram Worker - One-Time Account Login
echo ============================================================
echo.
echo Opening a Chrome browser window...
echo Please log into the Instagram account you want to use for commenting.
echo.
python workers\instagram_auto_commenter.py --login
pause
