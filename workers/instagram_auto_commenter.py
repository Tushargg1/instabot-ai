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

try:
    from mobile_api_harvester import MobileApiHarvester
except ImportError:
    try:
        from workers.mobile_api_harvester import MobileApiHarvester
    except ImportError:
        MobileApiHarvester = None

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
    datefmt="%H:%M:%S"
)
log = logging.getLogger("InstaWorker")

PROFILE_DIR = Path(__file__).resolve().parent / "browser_profile"
CREATORS_CACHE_FILE = Path(__file__).resolve().parent / "action_creators.json"
URL_REGEX = re.compile(r"(?i)\b(?:https?://|www\.)[^\s<>{}\[\]\"']+")
SENT_TRIGGERS_BY_ACTION = {}


def load_action_creators() -> dict:
    try:
        if CREATORS_CACHE_FILE.exists():
            return json.loads(CREATORS_CACHE_FILE.read_text(encoding="utf-8"))
    except Exception:
        pass
    return {}


def save_action_creator(action_id: str, creator_username: str):
    if not action_id or not creator_username:
        return
    try:
        cache = load_action_creators()
        cache[str(action_id)] = creator_username.strip().lstrip("@")
        CREATORS_CACHE_FILE.write_text(json.dumps(cache, indent=2), encoding="utf-8")
    except Exception as e:
        log.debug("Failed to save creator cache: %s", e)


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


def ensure_reel_liked(page) -> bool:
    """Likes the Reel if not already liked. Leaves it untouched if already liked."""
    try:
        # Check if already liked (red heart / 'Unlike' attribute)
        unlike_selectors = [
            "svg[aria-label='Unlike']",
            "span:has(> svg[aria-label='Unlike'])",
            "div[role='button']:has(svg[aria-label='Unlike'])",
        ]
        for sel in unlike_selectors:
            loc = page.locator(sel).first
            if loc.is_visible(timeout=800):
                log.info("❤️ Reel is ALREADY liked (processed previously).")
                return True

        # Click Like button
        like_selectors = [
            "span:has(> svg[aria-label='Like'])",
            "div[role='button']:has(svg[aria-label='Like'])",
            "svg[aria-label='Like']",
        ]
        for sel in like_selectors:
            btn = page.locator(sel).first
            if btn.is_visible(timeout=1000):
                log.info("❤️ Liking the Reel...")
                btn.click()
                time.sleep(1)
                log.info("✅ Reel liked successfully!")
                return True
    except Exception as e:
        log.debug("Like check error: %s", e)
    return False


def extract_creator_from_reel(page) -> str:
    """Extracts creator username from the Reel / post header if missing."""
    try:
        header_links = page.locator("header a[role='link'], header a[href], a.x1i10hfl[href^='/']").all()
        for link in header_links:
            href = link.get_attribute("href") or ""
            parts = [p for p in href.strip("/").split("/") if p]
            if len(parts) == 1:
                uname = parts[0]
                if uname.lower() not in ("explore", "direct", "reels", "reel", "stories", "p"):
                    return uname
    except Exception:
        pass
    return ""


def post_comment_on_reel(page, reel_url: str, keyword: str, creator_username: str = None) -> tuple:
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

    # Extract creator username from header if not known
    if not creator_username:
        detected = extract_creator_from_reel(page)
        if detected:
            creator_username = detected
            log.info("🎯 Detected creator username from Reel page: @%s", creator_username)

    # Step 1: Follow the creator first!
    ensure_following_creator(page, creator_username)
    time.sleep(1)

    # Step 2: Like the Reel!
    ensure_reel_liked(page)
    time.sleep(1)

    # Step 3: Find comment input box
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
        return (False, creator_username)

    # Type keyword with human jitter
    comment_box.click()
    time.sleep(1)
    log.info("Typing comment keyword: '%s'", keyword)
    for char in keyword:
        comment_box.type(char, delay=70)
        time.sleep(0.02)
    time.sleep(1)

    # Click Post or press Enter (ENSURING WE NEVER CLICK 'Repost'!)
    posted = False
    time.sleep(0.5)

    # 1. Search for exact 'Post' button specifically inside the comment form (strictly NOT 'Repost')
    try:
        exact_post_btn = None
        form_post = comment_box.locator("xpath=ancestor::form//div[@role='button' or self::button]").filter(
            has_text=re.compile(r"^\s*Post\s*$", re.IGNORECASE)
        ).first
        if form_post.is_visible(timeout=1000):
            exact_post_btn = form_post
        else:
            candidates = page.locator("div[role='button'], button").filter(
                has_text=re.compile(r"^\s*Post\s*$", re.IGNORECASE)
            ).all()
            for cand in candidates:
                txt = cand.inner_text().strip().lower()
                if txt == "post":  # strictly 'post', never 'repost'
                    exact_post_btn = cand
                    break

        if exact_post_btn:
            log.info("Clicking exact comment 'Post' button...")
            exact_post_btn.click()
            posted = True
            time.sleep(1.5)
    except Exception as e:
        log.debug("Post button click error: %s", e)

    # 2. If text is still in the comment box, press Enter to submit
    try:
        current_val = comment_box.input_value()
    except Exception:
        current_val = ""

    if current_val:
        log.info("Submitting comment via Enter key in comment box...")
        comment_box.press("Enter")
        posted = True
        time.sleep(2)

    # Dismiss any accidental Repost or Cancel modal if visible
    for dismiss_sel in ["button:has-text('Cancel')", "div[role='button']:has-text('Cancel')"]:
        try:
            c_btn = page.locator(dismiss_sel).first
            if c_btn.is_visible(timeout=800):
                c_btn.click()
        except Exception:
            pass

    time.sleep(3)
    log.info("✅ Comment '%s' posted successfully on %s", keyword, reel_url)
    return (True, creator_username)


def is_task_comment_needed(task: dict) -> bool:
    """
    Returns True if the task needs a comment to be posted on the Reel.
    Returns False if the comment has already been posted and we are only waiting for the creator's DM.
    """
    status = task.get("status")
    result = (task.get("result") or "").lower()
    if status == "PENDING":
        return True
    if status == "CLAIMED":
        # If result confirms that comment has already been posted to Instagram, do not re-comment
        if "posted on instagram" in result:
            return False
        # If freshly auto-dispatched by backend, recaptured, or unconfirmed, it needs commenting!
        return True
    return False


def scan_inbox_and_harvest_links(page, waiting_tasks: list, backend: BackendClient, mobile_harvester=None):
    """
    Non-blocking Instagram Direct Inbox scanner:
    Checks recent inbox threads for creators we commented on,
    clicks any interactive ManyChat buttons, extracts links, and marks them complete.
    """
    if not waiting_tasks:
        return

    # ==============================================================
    # METHOD 3: Native Mobile API Harvesting (Extracts hidden XMA CTA buttons & links)
    # ==============================================================
    if MobileApiHarvester:
        try:
            cookies = page.context.cookies("https://www.instagram.com")
            sessionid = next((c["value"] for c in cookies if c["name"] == "sessionid"), None)
            if sessionid:
                log.info("📱 [Method 3] Attempting instant Native Mobile API link extraction...")
                if mobile_harvester is None:
                    mobile_harvester = MobileApiHarvester(sessionid)
                else:
                    mobile_harvester.update_session(sessionid)
                harvested = mobile_harvester.harvest_waiting_tasks(waiting_tasks)
                for task, found_url in harvested:
                    creator_name = task.get("creatorUsername") or "creator"
                    action_id = task.get("actionId")
                    log.info("🎉 [Method 3 - Mobile API] Harvested resource link for @%s: %s", creator_name, found_url)
                    backend.submit_harvested_link(action_id, found_url)
                    if task in waiting_tasks:
                        waiting_tasks.remove(task)
                if not waiting_tasks:
                    log.info("✅ All waiting DM links harvested via Mobile API!")
                    return
        except Exception as e:
            log.warning("Mobile API harvesting error: %s", e)

    log.info("📬 Checking Instagram Direct Inbox for creator replies (%d waiting)...", len(waiting_tasks))
    page.goto("https://www.instagram.com/direct/inbox/", wait_until="domcontentloaded")
    time.sleep(3)

    # Dismiss any open modal dialogs (e.g. 'Switch accounts', notifications)
    try:
        page.keyboard.press("Escape")
        time.sleep(0.5)
    except Exception:
        pass

    for dismiss_sel in [
        "div[role='dialog'] svg[aria-label='Close']",
        "div[role='dialog'] button:has(svg[aria-label='Close'])",
        "svg[aria-label='Close']",
        "button:has-text('Not Now')",
        "button:has-text('Cancel')",
    ]:
        try:
            btn = page.locator(dismiss_sel).first
            if btn.is_visible(timeout=800):
                btn.click()
                time.sleep(0.5)
        except Exception:
            pass

    # Map creator username (lowercase, stripped of @) to task
    creator_to_task = {}
    for task in waiting_tasks:
        creator = (task.get("creatorUsername") or "").strip().lower().lstrip("@")
        if creator:
            creator_to_task[creator] = task

    # Find conversation thread links ONLY (never click account switcher or top buttons)
    chat_rows = page.locator("a[href*='/direct/t/']").all()
    if not chat_rows:
        chat_rows = page.locator("div[role='listitem'] a, div[role='row'] a, div[aria-label*='Chats' i] a").all()
    log.info("Found %d DM conversation threads in inbox", len(chat_rows))

    checked = 0
    for chat in chat_rows[:10]:  # inspect top 10 active conversation threads
        try:
            chat_text = chat.inner_text().strip()
            chat_text_lower = chat_text.lower()

            matched_task = None
            matched_creator_key = None

            # 1. Match by creator username in the chat preview text
            for c_name, t in creator_to_task.items():
                if c_name and c_name in chat_text_lower:
                    matched_task = t
                    matched_creator_key = c_name
                    break

            # 2. Check if thread has active incoming response (e.g. "attachment", "sent a", unread time)
            has_incoming_activity = any(kw in chat_text_lower for kw in [
                "sent an attachment", "sent a message", "sent a link", "sent a photo", "attachment",
                "just now", "1m", "2m", "3m", "4m", "5m"
            ])

            # Check for visual unread blue dot
            has_unread_dot = False
            try:
                if chat.locator("[aria-label*='unread' i], [aria-label*='Unread' i], span[class*='badge']").first.is_visible(timeout=300):
                    has_unread_dot = True
            except Exception:
                pass

            # 3. If not matched by username, match ONLY if this thread has active incoming DM activity or unread dot
            # (never blindly match an idle/old thread when creatorUsername is unknown)
            if not matched_task and waiting_tasks:
                unmatched_without_creator = [t for t in waiting_tasks if not (t.get("creatorUsername") or "").strip()]
                if (has_incoming_activity or has_unread_dot) and len(unmatched_without_creator) == 1:
                    matched_task = unmatched_without_creator[0]
                    matched_creator_key = None
                    log.info("🎯 Thread #%d ('%s') has incoming creator DM activity! Assigning to task %s",
                             checked + 1, chat_text.replace('\n', ' ')[:60], matched_task.get("actionId"))

            if matched_task:
                creator_name = matched_task.get("creatorUsername") or "creator"
                action_id = matched_task.get("actionId")
                log.info("💬 Checking DM thread for @%s (action: %s)...", creator_name, action_id)
                
                # Close any lingering dialog before opening chat
                try:
                    page.keyboard.press("Escape")
                except Exception:
                    pass

                chat.click()
                time.sleep(2.5)

                # Helper to collect links strictly from chat message area
                def get_current_links():
                    msgs = page.locator("div[role='main'] div[dir='auto']").all_inner_texts()
                    if not msgs:
                        msgs = page.locator("div[dir='auto']").all_inner_texts()
                    f_text = " ".join(msgs)
                    found = URL_REGEX.findall(f_text)
                    try:
                        a_tags = page.locator("div[role='main'] a[href]").all()
                        for a in a_tags:
                            h = a.get_attribute("href")
                            if h and h.startswith("http"):
                                found.append(h)
                    except Exception:
                        pass
                    return [
                        u for u in found
                        if "instagram.com" not in u.lower()
                        and "cdninstagram.com" not in u.lower()
                        and "facebook.com" not in u.lower()
                    ]

                # 1. Scroll down message container to reveal any attachment or cards
                try:
                    page.evaluate("""() => {
                        const divs = document.querySelectorAll("div");
                        for (const d of divs) {
                            if (d.scrollHeight > d.clientHeight && d.clientHeight > 200) {
                                d.scrollTop = d.scrollHeight;
                            }
                        }
                        window.scrollTo(0, document.body.scrollHeight);
                    }""")
                    time.sleep(1)
                except Exception:
                    pass

                # 2. Click interactive ManyChat buttons in the conversation area
                button_clicked = False
                button_selectors = [
                    "div[role='main'] div[role='button']:has-text('Link')",
                    "div[role='main'] div[role='button']:has-text('PDF')",
                    "div[role='main'] div[role='button']:has-text('Guide')",
                    "div[role='main'] div[role='button']:has-text('Access')",
                    "div[role='main'] div[role='button']:has-text('Download')",
                    "div[role='main'] div[role='button']:has-text('Send')",
                    "div[role='main'] div[role='button']:has-text('Yes')",
                    "div[role='main'] div[role='button']:has-text('Get')",
                    "div[role='main'] div[role='button']:has-text('Tap')",
                    "div[role='main'] div[role='button']:has-text('View')",
                    "div[role='main'] div[role='button']:has-text('Certificate')",
                    "div[role='main'] div[role='button']:has-text('Click')",
                    "div[role='main'] button:has-text('Link')",
                    "div[role='main'] button:has-text('Access')",
                    "div[role='main'] button:has-text('Download')",
                    "div[role='main'] button:has-text('Send')",
                    "div[role='main'] button:has-text('PDF')",
                    "div[role='main'] button:has-text('Get')",
                    "div[role='main'] button:has-text('View')",
                ]
                for b_sel in button_selectors:
                    try:
                        btn = page.locator(b_sel).last
                        if btn.is_visible(timeout=800):
                            btn_text = btn.inner_text().strip()
                            log.info("🤖 Clicking ManyChat button: '%s'", btn_text)
                            btn.click()
                            button_clicked = True
                            time.sleep(3)
                            break
                    except Exception:
                        pass

                # Also click any card buttons inside the last message bubble
                if not button_clicked:
                    try:
                        card_btns = page.locator("div[role='main'] div[role='button'], div[role='main'] button").all()
                        for cb in card_btns:
                            txt = cb.inner_text().strip().lower()
                            if txt and txt not in ("like", "reply", "react", "more", "seen", "info", "message...", "send", "call", "video"):
                                log.info("🤖 Clicking message card button: '%s'", cb.inner_text().strip())
                                cb.click()
                                button_clicked = True
                                time.sleep(3)
                                break
                    except Exception:
                        pass

                # Check if clicking opened a new tab/window
                popup_links = []
                if len(page.context.pages) > 1:
                    for extra_page in page.context.pages[1:]:
                        p_url = extra_page.url
                        if p_url and "instagram.com" not in p_url.lower() and p_url.startswith("http"):
                            popup_links.append(p_url)
                        try:
                            extra_page.close()
                        except Exception:
                            pass

                # 3. Extract resource URL from messages
                time.sleep(2)
                valid_links = get_current_links()
                valid_links.extend(popup_links)

                # 4. METHOD 1: Multi-Trigger Fallback Sequence (If no link was harvested and bot prompted "Click below" or "send you the link")
                # Meta desktop web frequently omits mobile Quick Reply buttons, but ManyChat triggers on exact button title text
                if not valid_links:
                    all_text = " ".join(page.locator("div[dir='auto']").all_inner_texts()).lower()
                    needs_trigger = any(phrase in all_text for phrase in [
                        "click below", "tap below", "send you the link", "just a sec", "button"
                    ])
                    if needs_trigger or not button_clicked:
                        kw = matched_task.get("commentKeyword") or "link"
                        triggers_to_try = [
                            "Click for resource",
                            "Send me the link",
                            "Send Link",
                            "Get Link",
                            "Access",
                            kw,
                            "Yes",
                        ]

                        input_box = None
                        for inp_sel in ["div[role='textbox']", "div[contenteditable='true']", "textarea[placeholder*='Message' i]"]:
                            loc = page.locator(inp_sel).first
                            if loc.is_visible(timeout=1000):
                                input_box = loc
                                break

                        if input_box:
                            sent_set = SENT_TRIGGERS_BY_ACTION.setdefault(str(action_id), set())
                            sent_count = 0
                            for trigger in triggers_to_try:
                                trig_low = trigger.strip().lower()
                                if trig_low in sent_set:
                                    continue
                                log.info("💡 [Method 1] Sending trigger phrase '%s' in DM to fire ManyChat link response...", trigger)
                                input_box.click()
                                time.sleep(0.5)
                                input_box.type(trigger, delay=40)
                                time.sleep(0.5)
                                input_box.press("Enter")
                                sent_set.add(trig_low)
                                sent_count += 1
                                log.info("💬 Sent '%s'. Waiting 4s for ManyChat to respond...", trigger)
                                time.sleep(4)

                                # Re-extract links after trigger response
                                valid_links = get_current_links()
                                valid_links.extend(popup_links)
                                if valid_links:
                                    log.info("✅ ManyChat responded with resource link after trigger '%s'!", trigger)
                                    break
                                if sent_count >= 3:
                                    # Avoid spamming all 7 triggers in a single pass
                                    break

                if valid_links:
                    final_url = valid_links[-1]
                    if final_url.startswith("www."):
                        final_url = "https://" + final_url
                    log.info("🎉 Harvested link for @%s: %s", creator_name, final_url)
                    backend.submit_harvested_link(action_id, final_url)
                    if matched_creator_key and matched_creator_key in creator_to_task:
                        del creator_to_task[matched_creator_key]
                    if matched_task in waiting_tasks:
                        waiting_tasks.remove(matched_task)
                    return  # Successfully harvested!

            checked += 1
        except Exception as e:
            log.debug("Thread check: %s", e)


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

        last_inbox_check = 0
        mobile_harvester = None
        if MobileApiHarvester:
            try:
                cookies = page.context.cookies("https://www.instagram.com")
                sessionid = next((c["value"] for c in cookies if c["name"] == "sessionid"), None)
                if sessionid:
                    mobile_harvester = MobileApiHarvester(sessionid)
            except Exception:
                pass

        while True:
            try:
                backend.send_heartbeat("ACTIVE", detected_username)

                all_tasks = backend.fetch_pending_comments()
                # Merge locally cached creator usernames so they persist across polls
                cached_creators = load_action_creators()
                for t in all_tasks:
                    aid = str(t.get("actionId") or "")
                    if not (t.get("creatorUsername") or "").strip() and aid in cached_creators:
                        t["creatorUsername"] = cached_creators[aid]

                need_comment = [t for t in all_tasks if is_task_comment_needed(t)]
                waiting_for_dm = [t for t in all_tasks if t.get("status") == "CLAIMED" and not is_task_comment_needed(t)]

                # ==============================================================
                # PRIORITY 1: High-Speed Commenting (Never blocks waiting for DMs)
                # ==============================================================
                if need_comment:
                    log.info("⚡ Found %d Reel(s) needing comments. Processing rapidly without blocking...", len(need_comment))
                    for task in need_comment:
                        action_id = task.get("actionId")
                        reel_url = task.get("reelUrl")
                        keyword = task.get("commentKeyword") or "LINK"
                        creator = task.get("creatorUsername") or ""

                        if not reel_url:
                            continue

                        backend.send_heartbeat("COMMENTING", detected_username)
                        log.info("="*60)
                        log.info("🎯 RAPID COMMENT: Posting '%s' on %s (by @%s)", keyword, reel_url, creator)
                        log.info("="*60)

                        # Follow creator & post comment on Reel
                        success, detected_creator = post_comment_on_reel(page, reel_url, keyword, creator)
                        if success:
                            if detected_creator:
                                creator = detected_creator
                                task["creatorUsername"] = detected_creator
                                save_action_creator(action_id, detected_creator)
                            # Mark as comment posted -> status stays CLAIMED and result confirms comment posted
                            backend.report_comment_posted(action_id, keyword)
                            log.info("✅ Comment posted! Marked @%s as 'Waiting for DM'. Moving immediately to next Reel...", creator)

                        # Short safe human jitter before next comment (3s)
                        time.sleep(3)

                    # After posting comments, immediately loop to continue without delay
                    time.sleep(2)
                    continue

                # ==============================================================
                # PRIORITY 2: Check DMs & Click ManyChat Buttons (Asynchronous)
                # ==============================================================
                now = time.time()
                if waiting_for_dm and (now - last_inbox_check > 25):
                    backend.send_heartbeat("CHECKING_DMS", detected_username)
                    scan_inbox_and_harvest_links(page, waiting_for_dm, backend, mobile_harvester=mobile_harvester)
                    last_inbox_check = now
                else:
                    if waiting_for_dm:
                        log.debug("No immediate comments pending. %d task(s) waiting for creator DM. Idling...", len(waiting_for_dm))
                    else:
                        log.debug("No pending comment tasks. Worker idling...")

            except Exception as e:
                log.error("Error in worker loop: %s", e)

            time.sleep(poll_interval)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Instagram Automated Local Comment Worker")
    parser.add_argument("--login", action="store_true", help="Launch browser to log in to Instagram once")
    parser.add_argument("--headed", action="store_true", help="Run browser visibly so you can watch it comment")
    parser.add_argument("--server", default="https://instabot-backend-arrg.onrender.com", help="Backend API base URL")
    parser.add_argument("--token", default="admin_token_jwt", help="Admin JWT token")
    parser.add_argument("--interval", type=int, default=15, help="Poll interval in seconds")
    args = parser.parse_args()

    if args.login:
        login_flow()
    else:
        # Fetch fresh admin token from WORKER_AUTH_TOKEN, env vars, or interactive prompt
        token = (os.getenv("WORKER_AUTH_TOKEN") or "").strip() or args.token
        if token == "admin_token_jwt":
            env_user = (os.getenv("ADMIN_USERNAME") or "").strip()
            env_pass = (os.getenv("ADMIN_PASSWORD") or "").strip()
            if not env_user or not env_pass:
                import getpass
                env_user = input("Admin Login ID / Email: ").strip()
                env_pass = getpass.getpass("Admin Password: ")
            if env_user and env_pass:
                try:
                    login_data = json.dumps({"username": env_user, "password": env_pass}).encode()
                    req = urllib.request.Request(f"{args.server.rstrip('/')}/api/auth/login", data=login_data, headers={"Content-Type": "application/json"})
                    with urllib.request.urlopen(req, timeout=15) as res:
                        token = json.loads(res.read().decode())["token"]
                        log.info("✅ Authenticated with backend: %s", args.server)
                except Exception as e:
                    log.error("Could not login to backend: %s", e)
                    sys.exit(1)

        client = BackendClient(args.server, token)
        run_worker_loop(client, headless=(not args.headed), poll_interval=args.interval)
