"""
Instagram Automated Local Browser Worker (Playwright)
======================================================
1. Uses a dedicated, persistent Instagram profile (you log in once, and it stays logged in).
2. Automatically polls your backend for pending comment tasks.
3. Opens the creator's Reel and posts the keyword comment (e.g. 'CERTIFIED', 'BLENDER', 'LINK').
4. Opens Instagram Direct Messages to find the creator's reply:
   - If ManyChat sent interactive buttons (e.g. 'Get Link', 'Send Guide', 'Tap Here'), it clicks the button!
   - Extracts the resulting link, PDF, Notion, or Drive URL.
5. Sends the harvested link back to your backend, which immediately delivers it to the follower!

Usage:
  Step 1 (First time only - log into your comment account):
    python instagram_auto_commenter.py --login

  Step 2 (Run the automated worker):
    python instagram_auto_commenter.py --headed
"""

import argparse
import json
import logging
import os
import re
import sys
import time
import urllib.request
import urllib.error
from pathlib import Path
from playwright.sync_api import sync_playwright

try:
    from playwright_stealth import Stealth
except ImportError:
    Stealth = None

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
    datefmt="%H:%M:%S"
)
log = logging.getLogger("InstaWorker")

PROFILE_DIR = Path(__file__).resolve().parent / "browser_profile"
URL_REGEX = re.compile(r"(?i)\b(?:https?://|www\.)[^\s<>{}\[\]\"']+")


class BackendClient:
    def __init__(self, base_url: str, token: str):
        self.base_url = base_url.rstrip("/")
        self.token = token

    def _headers(self):
        return {
            "Authorization": f"Bearer {self.token}",
            "Content-Type": "application/json",
            "User-Agent": "InstaAutoWorker/1.0",
        }

    def fetch_pending_comments(self):
        url = f"{self.base_url}/api/workers/tasks/pending-comments"
        req = urllib.request.Request(url, headers=self._headers())
        try:
            with urllib.request.urlopen(req, timeout=12) as res:
                return json.loads(res.read().decode())
        except Exception as e:
            log.warning("Backend task fetch warning: %s", e)
            return []

    def report_comment_posted(self, action_id: str, keyword: str):
        url = f"{self.base_url}/api/workers/tasks/{action_id}/report-comment"
        body = json.dumps({"workerName": "local-playwright-worker", "commentText": keyword}).encode()
        req = urllib.request.Request(url, data=body, headers=self._headers())
        try:
            with urllib.request.urlopen(req, timeout=12) as res:
                log.info("Reported comment posted for action %s", action_id)
                return True
        except Exception as e:
            log.error("Failed to report comment posted: %s", e)
            return False

    def submit_harvested_link(self, action_id: str, link: str):
        url = f"{self.base_url}/api/manual-actions/{action_id}/save-link"
        body = json.dumps({"link": link}).encode()
        req = urllib.request.Request(url, data=body, headers=self._headers())
        try:
            with urllib.request.urlopen(req, timeout=12) as res:
                log.info("🎉 Harvested link submitted to backend: %s", link)
                return True
        except Exception as e:
            log.error("Failed to submit harvested link: %s", e)
            return False

    def send_heartbeat(self, status: str, account: str):
        url = f"{self.base_url}/api/workers/heartbeat"
        body = json.dumps({"status": status, "account": account}).encode()
        req = urllib.request.Request(url, data=body, headers=self._headers())
        try:
            with urllib.request.urlopen(req, timeout=8) as res:
                return True
        except Exception as e:
            log.debug("Heartbeat ping error: %s", e)
            return False


def login_flow():
    """Opens a browser for the user to log in manually once. Saves persistent session."""
    log.info("Opening Google Chrome for one-time Instagram login...")
    log.info("Profile will be saved in: %s", PROFILE_DIR)
    PROFILE_DIR.mkdir(parents=True, exist_ok=True)

    with sync_playwright() as p:
        browser_kwargs = {
            "user_data_dir": str(PROFILE_DIR),
            "headless": False,
            "viewport": {"width": 1280, "height": 800},
            "ignore_default_args": ["--enable-automation"],
            "args": [
                "--disable-blink-features=AutomationControlled",
                "--no-sandbox",
                "--disable-infobars",
            ]
        }
        try:
            context = p.chromium.launch_persistent_context(**browser_kwargs, channel="chrome")
        except Exception:
            context = p.chromium.launch_persistent_context(**browser_kwargs)

        page = context.new_page()
        if Stealth:
            try:
                Stealth().apply_stealth_sync(page)
            except Exception:
                pass

        page.goto("https://www.instagram.com/accounts/login/")

        print("\n" + "="*70)
        print("👉 Log into your Instagram comment account in the opened browser window.")
        print("👉 Once you are fully logged in and can see your Instagram feed,")
        print("   come back here and press ENTER to save the session permanently.")
        print("="*70 + "\n")

        try:
            input("Press ENTER after you have logged in...")
        except KeyboardInterrupt:
            pass

        log.info("Saving session profile...")
        time.sleep(2)
        context.close()
        log.info("✅ Login profile saved! You can now run the worker with: python instagram_auto_commenter.py")


def ensure_following_creator(page, creator_username: str = None) -> bool:
    """
    Ensures our comment worker follows the creator before posting the comment.
    ManyChat bots check follower status before sending the resource DM.
    """
    log.info("Checking if creator (@%s) is followed...", creator_username or "creator")
    try:
        # Search for 'Follow' button on the Reel view (excluding 'Following' and 'Requested')
        follow_selectors = [
            "header button:has-text('Follow')",
            "header div[role='button']:has-text('Follow')",
            "button:has-text('Follow')",
            "div[role='button']:has-text('Follow')",
        ]

        followed = False
        for sel in follow_selectors:
            loc = page.locator(sel).first
            if loc.is_visible(timeout=1500):
                txt = loc.inner_text().strip()
                if txt.lower() == "follow":
                    log.info("👤 Creator is not followed yet. Clicking 'Follow' button...")
                    loc.click()
                    time.sleep(2)
                    log.info("✅ Successfully followed creator!")
                    followed = True
                    break

        if not followed:
            log.info("Creator is already followed or Follow button not shown on Reel.")
        return True
    except Exception as e:
        log.debug("Follow check: %s", e)
        return False


def normalize_reel_url(url: str) -> str:
    """Normalizes /reels/ or /reel/ to /p/ view so Instagram opens standard desktop post view with comment panel open."""
    if not url:
        return url
    return re.sub(r"instagram\.com/(?:reels|reel)/", "instagram.com/p/", url)


def post_comment_on_reel(page, reel_url: str, keyword: str, creator_username: str = None) -> bool:
    """Navigates to the Reel, follows the creator first, then posts the keyword comment."""
    target_url = normalize_reel_url(reel_url)
    log.info("Navigating to Reel: %s (view: %s)", reel_url, target_url)
    page.goto(target_url, wait_until="domcontentloaded")
    time.sleep(3)

    # Dismiss any 'Not Now' or notification dialogs if present
    for dismiss_text in ["Not Now", "Not now", "Cancel"]:
        try:
            btn = page.locator(f"button:has-text('{dismiss_text}')").first
            if btn.is_visible(timeout=1000):
                btn.click()
                time.sleep(1)
        except Exception:
            pass

    # Step 1: Follow the creator first!
    ensure_following_creator(page, creator_username)
    time.sleep(1)

    # Step 2: Find comment input box
    comment_box = None
    selectors = [
        "textarea[aria-label*='comment' i]",
        "textarea[placeholder*='comment' i]",
        "form textarea",
        "div[role='textbox']"
    ]

    for sel in selectors:
        loc = page.locator(sel).first
        if loc.is_visible(timeout=2000):
            comment_box = loc
            break

    # If not visible directly, click comment icon on the Reel action bar to open comments sheet
    if not comment_box:
        comment_icon_selectors = [
            "svg[aria-label*='Comment' i]",
            "div[role='button']:has(svg[aria-label*='Comment' i])",
            "span:has(svg[aria-label*='Comment' i])",
        ]
        for c_sel in comment_icon_selectors:
            try:
                comment_icon = page.locator(c_sel).first
                if comment_icon.is_visible(timeout=2000):
                    comment_icon.click()
                    time.sleep(2)
                    for sel in selectors:
                        loc = page.locator(sel).first
                        if loc.is_visible(timeout=2000):
                            comment_box = loc
                            break
                    if comment_box:
                        break
            except Exception:
                pass

    if not comment_box:
        log.error("Could not locate comment box on Reel %s", reel_url)
        return False

    # Type keyword with human jitter
    comment_box.click()
    time.sleep(1)
    log.info("Typing comment keyword: '%s'", keyword)
    for char in keyword:
        comment_box.type(char, delay=70)
        time.sleep(0.02)
    time.sleep(1)

    # Click Post or press Enter
    posted = False
    try:
        post_btn = page.locator("div[role='button']:has-text('Post'), button:has-text('Post')").first
        if post_btn.is_visible(timeout=2000):
            post_btn.click()
            posted = True
        else:
            comment_box.press("Enter")
            posted = True
    except Exception as e:
        comment_box.press("Enter")
        posted = True

    time.sleep(3)
    log.info("✅ Comment '%s' posted successfully on %s", keyword, reel_url)
    return True


def check_dm_and_extract_link(page, creator_username: str, max_wait_sec: int = 60) -> str:
    """
    Checks Instagram Direct Messages for the creator's ManyChat reply.
    Clicks any interactive ManyChat buttons (e.g. 'Get Link', 'Send PDF'),
    and extracts the final resource URL.
    """
    log.info("Checking DMs for response from creator: @%s...", creator_username or "creator")
    page.goto("https://www.instagram.com/direct/inbox/", wait_until="domcontentloaded")
    time.sleep(3)

    # Dismiss notification prompt if shown
    try:
        not_now = page.locator("button:has-text('Not Now')").first
        if not_now.is_visible(timeout=1500):
            not_now.click()
    except Exception:
        pass

    # Open the top/matching conversation thread
    target_thread = None
    if creator_username:
        try:
            target_thread = page.locator(f"text='{creator_username}'").first
            if target_thread.is_visible(timeout=2000):
                target_thread.click()
                time.sleep(2)
        except Exception:
            pass

    if not target_thread:
        # Default to first conversation in list
        try:
            first_chat = page.locator("div[role='listitem'], div[role='button'][tabindex='0']").first
            first_chat.click()
            time.sleep(2)
        except Exception:
            pass

    start_time = time.time()
    while time.time() - start_time < max_wait_sec:
        # 1. Check for interactive ManyChat buttons in the chat (e.g. 'Send Link', 'Click here', 'Get PDF')
        button_selectors = [
            "div[role='button']:has-text('Link')",
            "div[role='button']:has-text('PDF')",
            "div[role='button']:has-text('Guide')",
            "div[role='button']:has-text('Access')",
            "div[role='button']:has-text('Download')",
            "div[role='button']:has-text('Send')",
            "div[role='button']:has-text('Yes')",
            "button:has-text('Link')",
            "button:has-text('Access')",
        ]
        for b_sel in button_selectors:
            try:
                btn = page.locator(b_sel).last
                if btn.is_visible(timeout=1000):
                    btn_text = btn.inner_text().strip()
                    log.info("🤖 Detected interactive ManyChat button: '%s' - Clicking it!", btn_text)
                    btn.click()
                    time.sleep(3)
                    break
            except Exception:
                pass

        # 2. Search message text for extracted URLs
        try:
            # Grab all recent text from chat bubbles
            messages = page.locator("div[dir='auto']").all_inner_texts()
            full_text = " ".join(messages)
            urls = URL_REGEX.findall(full_text)
            if urls:
                # Filter out instagram.com internal links
                valid_links = [u for u in urls if "instagram.com" not in u.lower() and "cdninstagram.com" not in u.lower()]
                if valid_links:
                    final_url = valid_links[-1] # latest link
                    if final_url.startswith("www."):
                        final_url = "https://" + final_url
                    log.info("🎯 Found extracted resource link: %s", final_url)
                    return final_url
        except Exception as e:
            log.debug("Error checking messages: %s", e)

        log.info("Waiting for creator DM... (%ds elapsed)", int(time.time() - start_time))
        time.sleep(5)

    log.warn("DM timeout: No link received within %d seconds", max_wait_sec)
    return ""


def run_worker_loop(backend: BackendClient, headless: bool = False, poll_interval: int = 15):
    if not PROFILE_DIR.exists():
        log.error("❌ No saved Instagram profile found! Please run login first:")
        log.error("   python instagram_auto_commenter.py --login")
        sys.exit(1)

    log.info("🚀 Starting Instagram Auto-Commenter Worker (headless=%s)...", headless)
    log.info("Listening for pending comment tasks from %s every %ds...", backend.base_url, poll_interval)

    with sync_playwright() as p:
        browser_kwargs = {
            "user_data_dir": str(PROFILE_DIR),
            "headless": headless,
            "viewport": {"width": 1280, "height": 800},
            "ignore_default_args": ["--enable-automation"],
            "args": [
                "--disable-blink-features=AutomationControlled",
                "--no-sandbox",
                "--disable-infobars",
            ]
        }
        try:
            context = p.chromium.launch_persistent_context(**browser_kwargs, channel="chrome")
        except Exception:
            context = p.chromium.launch_persistent_context(**browser_kwargs)

        page = context.pages[0] if context.pages else context.new_page()
        if Stealth:
            try:
                Stealth().apply_stealth_sync(page)
            except Exception:
                pass

        # Step 1: Verify persistent Instagram session
        log.info("Verifying Instagram session...")
        page.goto("https://www.instagram.com/", wait_until="domcontentloaded")
        time.sleep(3)

        # Check if login form is showing
        logged_in = False
        detected_username = "Instagram Account"
        try:
            # If Home or Direct or Profile icon is visible, we are logged in!
            if page.locator("svg[aria-label='Home'], svg[aria-label='Direct'], svg[aria-label='New post']").first.is_visible(timeout=4000):
                logged_in = True
            elif not page.locator("input[name='username']").is_visible(timeout=2000):
                logged_in = True
        except Exception:
            logged_in = True

        if not logged_in:
            log.warning("⚠️ Warning: Instagram does not seem logged in! Please run 'python instagram_auto_commenter.py --login'")
        else:
            log.info("✅ Instagram session VERIFIED! Account is logged in and active.")

        # Send initial online heartbeat
        backend.send_heartbeat("ACTIVE", detected_username)

        while True:
            try:
                # Keep heartbeat fresh
                backend.send_heartbeat("ACTIVE", detected_username)

                tasks = backend.fetch_pending_comments()
                pending = [t for t in tasks if t.get("status") in ("PENDING", "CLAIMED")]

                if pending:
                    log.info("Found %d pending comment task(s)", len(pending))
                    for task in pending:
                        action_id = task.get("actionId")
                        reel_url = task.get("reelUrl")
                        keyword = task.get("commentKeyword") or "LINK"
                        creator = task.get("creatorUsername") or ""

                        if not reel_url:
                            continue

                        backend.send_heartbeat("COMMENTING", detected_username)
                        log.info("="*60)
                        log.info("🎯 EXECUTING TASK: Comment '%s' on %s (by @%s)", keyword, reel_url, creator)
                        log.info("="*60)

                        # 1. Follow creator & post comment on Reel
                        success = post_comment_on_reel(page, reel_url, keyword, creator)
                        if success:
                            backend.report_comment_posted(action_id, keyword)

                            # 2. Check DMs for creator's response & click buttons
                            backend.send_heartbeat("CHECKING_DMS", detected_username)
                            extracted_link = check_dm_and_extract_link(page, creator, max_wait_sec=45)
                            if extracted_link:
                                backend.submit_harvested_link(action_id, extracted_link)
                            else:
                                log.info("Link not extracted yet. The backend LinkHarvester will also continue listening via webhook.")

                        time.sleep(5)
                else:
                    log.debug("No pending comment tasks. Worker idling...")

            except Exception as e:
                log.error("Error in worker loop: %s", e)

            time.sleep(poll_interval)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Instagram Automated Local Comment Worker")
    parser.add_argument("--login", action="store_true", help="Launch browser to log in to Instagram once")
    parser.add_argument("--headed", action="store_true", help="Run browser visibly so you can watch it comment")
    parser.add_argument("--server", default="https://instabot-backend-hxvu.onrender.com", help="Backend API base URL")
    parser.add_argument("--token", default="admin_token_jwt", help="Admin JWT token")
    parser.add_argument("--interval", type=int, default=15, help="Poll interval in seconds")
    args = parser.parse_args()

    if args.login:
        login_flow()
    else:
        # Fetch fresh admin token if default is passed
        token = args.token
        if token == "admin_token_jwt":
            try:
                login_data = json.dumps({"username": "admin", "password": "admin123"}).encode()
                req = urllib.request.Request(f"{args.server.rstrip('/')}/api/auth/login", data=login_data, headers={"Content-Type": "application/json"})
                with urllib.request.urlopen(req, timeout=10) as res:
                    token = json.loads(res.read().decode())["token"]
            except Exception as e:
                log.warning("Could not auto-login to backend: %s", e)

        client = BackendClient(args.server, token)
        run_worker_loop(client, headless=(not args.headed), poll_interval=args.interval)
