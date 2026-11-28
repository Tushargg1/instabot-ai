@echo off
title Instagram Auto-Commenter Worker
echo ============================================================
echo   Instagram Auto-Commenter ^& Link Extractor Worker
echo ============================================================
echo.
echo Worker is active and listening for Reels!
echo Keep this window open. When a Reel task arrives,
echo it will automatically open the Reel, comment the keyword,
echo check DMs, click ManyChat buttons, and harvest the link!
echo.
python workers\instagram_auto_commenter.py --headed
pause
