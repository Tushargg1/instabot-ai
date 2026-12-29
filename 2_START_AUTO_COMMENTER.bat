@echo off
title Instagram Auto-Commenter Worker (Local Laptop)
echo ============================================================
echo   Instagram Auto-Commenter ^& Link Extractor Worker
echo ============================================================
echo.
echo Runs LOCALLY on your laptop IP (never from Render cloud IP).
echo Keep this window open. When a Reel task arrives, it opens
echo the Reel, comments the keyword, checks DMs, and saves the link!
echo.
python workers\instagram_auto_commenter.py --headed --server https://instabot-backend-arrg.onrender.com
pause
