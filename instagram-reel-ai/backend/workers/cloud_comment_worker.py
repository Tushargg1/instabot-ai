"""
Cloud-Native Instagram Auto-Commenter & ManyChat DM Harvester (No Browser Required)
===================================================================================
Runs 100% via Instagram's Mobile API (instagrapi) using sessionid — zero Chrome/Playwright
needed, ~30MB RAM, designed to run 24/7 inside the Render backend container or locally.

Capabilities:
1. Polls backend for pending COMMENT tasks.
2. Resolves Reel -> Creator username & user PK via Mobile API.
3. Follows the creator, Likes the Reel, and Posts the keyword comment.
4. Monitors Instagram Direct via Mobile API, detects hidden ManyChat XMA CTA buttons,
   triggers them, resolves redirects, and submits the final link to the backend.
"""

import argparse
import json
import logging
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

import instagrapi

try:
    from mobile_api_harvester import MobileApiHarvester
except ImportError:
    from workers.mobile_api_harvester import MobileApiHarvester

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
    datefmt="%H:%M:%S",
)
log = logging.getLogger("CloudWorker")

DEVICE_SETTINGS_FILE = Path(os.getenv("WORKER_DEVICE_FILE", "/tmp/ig_worker_device.json"))
CREATORS_CACHE_FILE = Path(os.getenv("WORKER_CREATORS_FILE", str(Path(__file__).resolve().parent / "action_creators.json")))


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
    def __init__(self, base_url: str, token: str, refresh_fn=None):
        self.base_url = base_url.rstrip("/")
        self.token = token
        self._refresh_fn = refresh_fn

    def _headers(self):
        return {
            "Authorization": f"Bearer {self.token}",
            "Content-Type": "application/json",
            "User-Agent": "InstaCloudWorker/2.0",
        }

    def _urlopen(self, url: str, data: bytes = None, timeout: int = 15):
        req = urllib.request.Request(url, data=data, headers=self._headers())
        try:
            return urllib.request.urlopen(req, timeout=timeout)
        except urllib.error.HTTPError as e:
            if e.code == 401 and self._refresh_fn:
                new_token = self._refresh_fn()
                if new_token and new_token != self.token:
                    self.token = new_token
                    retry_req = urllib.request.Request(url, data=data, headers=self._headers())
                    return urllib.request.urlopen(retry_req, timeout=timeout)
            raise

    def fetch_pending_comments(self) -> list:
        url = f"{self.base_url}/api/workers/tasks/pending-comments"
        try:
            with self._urlopen(url, timeout=15) as res:
                return json.loads(res.read().decode())
        except Exception as e:
            log.warning("Backend task fetch warning: %s", e)
            return []

    def fetch_worker_session_id(self) -> str:
        url = f"{self.base_url}/api/workers/session"
        try:
            with self._urlopen(url, timeout=10) as res:
                data = json.loads(res.read().decode())
                return (data.get("sessionId") or "").strip()
        except Exception:
            return ""

    def fetch_device_settings(self) -> str:
        url = f"{self.base_url}/api/workers/device"
        try:
            with self._urlopen(url, timeout=10) as res:
                data = json.loads(res.read().decode())
                return (data.get("deviceSettings") or "").strip()
        except Exception:
            return ""

    def save_device_settings(self, settings_json: str) -> bool:
        if not settings_json:
            return False
        url = f"{self.base_url}/api/workers/device"
        body = json.dumps({"deviceSettings": settings_json}).encode()
        try:
            with self._urlopen(url, data=body, timeout=12) as res:
                return True
        except Exception as e:
            log.debug("Could not persist device settings to DB: %s", e)
            return False

    def report_comment_posted(self, action_id: str, keyword: str) -> bool:
        url = f"{self.base_url}/api/workers/tasks/{action_id}/report-comment"
        body = json.dumps({"workerName": "cloud-mobile-worker", "commentText": keyword}).encode()
        try:
            with self._urlopen(url, data=body, timeout=15) as res:
                log.info("Reported comment posted for action %s", action_id)
                return True
        except Exception as e:
            log.error("Failed to report comment posted: %s", e)
            return False

    def submit_harvested_link(self, action_id: str, link: str) -> bool:
        url = f"{self.base_url}/api/manual-actions/{action_id}/save-link"
        body = json.dumps({"link": link}).encode()
        try:
            with self._urlopen(url, data=body, timeout=15) as res:
                log.info("🎉 Harvested link submitted to backend: %s", link)
                return True
        except Exception as e:
            log.error("Failed to submit harvested link: %s", e)
            return False

    def send_heartbeat(self, status: str, account: str):
        url = f"{self.base_url}/api/workers/heartbeat"
        body = json.dumps({"status": status, "account": account}).encode()
        try:
            with self._urlopen(url, data=body, timeout=8) as res:
                return True
        except Exception:
            return False


def is_task_comment_needed(task: dict) -> bool:
    status = task.get("status")
    result = (task.get("result") or "").lower()
    if status == "PENDING":
        return True
    if status == "CLAIMED":
        if "posted on instagram" in result:
            return False
        return True
    return False


def resolve_session_id(backend: BackendClient) -> str:
    env_sid = (os.getenv("WORKER_IG_SESSIONID") or "").strip()
    if env_sid:
        return env_sid
    backend_sid = backend.fetch_worker_session_id()
    if backend_sid:
        return backend_sid
    # Optional local fallback from Playwright browser_profile if running on dev laptop
    profile_dir = Path(__file__).resolve().parent / "browser_profile"
    if profile_dir.exists():
        try:
            from playwright.sync_api import sync_playwright
            with sync_playwright() as p:
                ctx = p.chromium.launch_persistent_context(
                    user_data_dir=str(profile_dir), headless=True, channel="chrome"
                )
                cookies = ctx.cookies("https://www.instagram.com")
                ctx.close()
            sid = next((c["value"] for c in cookies if c["name"] == "sessionid"), "")
            if sid:
                return sid
        except Exception as e:
            log.debug("Local browser_profile cookie read skipped: %s", e)
    return ""


def authenticate_client(sessionid: str, backend: BackendClient = None) -> tuple[instagrapi.Client, str]:
    cl = instagrapi.Client()
    proxy_url = (os.getenv("WORKER_PROXY_URL") or "").strip()
    if proxy_url:
        cl.set_proxy(proxy_url)

    # Restore persisted device fingerprint from DB if local /tmp file was wiped by a Render restart
    if not DEVICE_SETTINGS_FILE.exists() and backend is not None:
        db_settings = backend.fetch_device_settings()
        if db_settings:
            try:
                DEVICE_SETTINGS_FILE.parent.mkdir(parents=True, exist_ok=True)
                DEVICE_SETTINGS_FILE.write_text(db_settings, encoding="utf-8")
                log.info("📱 Restored persisted worker device settings from encrypted DB")
            except Exception as e:
                log.debug("Could not write restored device settings: %s", e)

    if DEVICE_SETTINGS_FILE.exists():
        try:
            cl.load_settings(DEVICE_SETTINGS_FILE)
        except Exception:
            pass
    cl.login_by_sessionid(sessionid)
    try:
        DEVICE_SETTINGS_FILE.parent.mkdir(parents=True, exist_ok=True)
        cl.dump_settings(DEVICE_SETTINGS_FILE)
        if backend is not None:
            backend.save_device_settings(DEVICE_SETTINGS_FILE.read_text(encoding="utf-8"))
    except Exception:
        pass
    me = cl.account_info()
    return cl, me.username


def execute_reel_actions(cl: instagrapi.Client, reel_url: str, keyword: str, creator_hint: str = "") -> tuple[bool, str]:
    """
    Follows creator, likes Reel, and posts keyword comment purely via Mobile API.
    Returns (success, creator_username).
    """
    try:
        media_pk = cl.media_pk_from_url(reel_url)
        info = cl.media_info(media_pk)
        creator_pk = info.user.pk
        creator_username = info.user.username or creator_hint

        log.info("🎯 Reel media_pk=%s | Creator=@%s (pk=%s)", media_pk, creator_username, creator_pk)

        # 1. Follow creator (if not already following)
        try:
            cl.user_follow(creator_pk)
            log.info("👤 Followed @%s (waiting 5s for Instagram follow state to propagate...)", creator_username)
            time.sleep(5)
        except Exception as e:
            log.debug("Follow check/action for @%s: %s", creator_username, e)

        # 2. Like the Reel (if not already liked)
        try:
            if not getattr(info, "has_liked", False):
                cl.media_like(media_pk)
                log.info("❤️ Liked Reel %s", media_pk)
                time.sleep(1.2)
            else:
                log.info("❤️ Reel %s is already liked", media_pk)
        except Exception as e:
            log.warning("Like failed on %s: %s", media_pk, e)

        # 3. Post the keyword comment
        comment = cl.media_comment(media_pk, keyword)
        log.info("💬 Commented '%s' on %s (comment_pk=%s)", keyword, reel_url, getattr(comment, "pk", "ok"))
        return True, creator_username
    except Exception as e:
        log.error("❌ Failed Reel action on %s: %s", reel_url, e)
        return False, creator_hint


def login_backend_token(server_url: str, token: str) -> str:
    env_token = (os.getenv("WORKER_AUTH_TOKEN") or "").strip()
    if env_token:
        return env_token
    if token and token != "admin_token_jwt":
        return token
    username = (os.getenv("ADMIN_USERNAME") or "").strip()
    password = (os.getenv("ADMIN_PASSWORD") or "").strip()
    if not username or not password:
        return token
    try:
        login_data = json.dumps({"username": username, "password": password}).encode()
        req = urllib.request.Request(
            f"{server_url.rstrip('/')}/api/auth/login",
            data=login_data,
            headers={"Content-Type": "application/json"},
        )
        with urllib.request.urlopen(req, timeout=12) as res:
            return json.loads(res.read().decode())["token"]
    except Exception as e:
        log.warning("Backend auto-login failed: %s", e)
        return token


def run_worker(server_url: str, token: str, poll_interval: int = 20, run_once: bool = False):
    initial_token = token
    token = login_backend_token(server_url, initial_token)
    backend = BackendClient(
        server_url,
        token,
        refresh_fn=(lambda: login_backend_token(server_url, initial_token)) if initial_token == "admin_token_jwt" else None,
    )

    cl = None
    harvester = None
    account_name = "workeraszz"
    current_sid = ""
    last_inbox_check = 0

    while True:
        try:
            # Refresh/initialize Instagram session if needed
            if cl is None:
                sid = resolve_session_id(backend)
                if not sid:
                    log.warning("⏳ Waiting for WORKER_IG_SESSIONID (env or /api/workers/session)...")
                    backend.send_heartbeat("WAITING_SESSION", "Not configured")
                    if run_once:
                        return
                    time.sleep(30)
                    continue
                cl, account_name = authenticate_client(sid, backend)
                current_sid = sid
                harvester = MobileApiHarvester(sid)
                harvester.cl = cl
                harvester._authenticated = True
                log.info("✅ Cloud Mobile Worker authenticated as @%s", account_name)

            backend.send_heartbeat("ACTIVE", account_name)

            all_tasks = backend.fetch_pending_comments()
            cached_creators = load_action_creators()
            for t in all_tasks:
                aid = str(t.get("actionId") or "")
                if not (t.get("creatorUsername") or "").strip() and aid in cached_creators:
                    t["creatorUsername"] = cached_creators[aid]
                # Backfill missing creator username for legacy CLAIMED tasks via Mobile API
                if not (t.get("creatorUsername") or "").strip() and t.get("reelUrl") and t.get("status") == "CLAIMED":
                    try:
                        mpk = cl.media_pk_from_url(t["reelUrl"])
                        minfo = cl.media_info(mpk)
                        if minfo and minfo.user and minfo.user.username:
                            t["creatorUsername"] = minfo.user.username
                            save_action_creator(aid, minfo.user.username)
                            log.info("🔍 Backfilled creator @%s for action %s", minfo.user.username, aid)
                    except Exception as e:
                        log.debug("Creator backfill skipped for %s: %s", aid, e)

            need_comment = [t for t in all_tasks if is_task_comment_needed(t)]
            waiting_for_dm = [t for t in all_tasks if t.get("status") == "CLAIMED" and not is_task_comment_needed(t)]

            # Priority 1: Follow + Like + Comment
            if need_comment:
                log.info("⚡ Found %d Reel(s) needing comments...", len(need_comment))
                for task in need_comment:
                    action_id = task.get("actionId")
                    reel_url = task.get("reelUrl")
                    keyword = task.get("commentKeyword") or "LINK"
                    creator = task.get("creatorUsername") or ""
                    if not reel_url:
                        continue

                    backend.send_heartbeat("COMMENTING", account_name)
                    ok, detected_creator = execute_reel_actions(cl, reel_url, keyword, creator)
                    if ok:
                        if detected_creator:
                            task["creatorUsername"] = detected_creator
                            save_action_creator(action_id, detected_creator)
                        backend.report_comment_posted(action_id, keyword)
                        waiting_for_dm.append(task)
                    time.sleep(3)

            # Priority 2: Check DMs & Harvest ManyChat Links
            now = time.time()
            if waiting_for_dm and (run_once or (now - last_inbox_check > 25)):
                backend.send_heartbeat("CHECKING_DMS", account_name)
                harvested = harvester.harvest_waiting_tasks(waiting_for_dm)
                for task, found_url in harvested:
                    c_name = task.get("creatorUsername") or "creator"
                    aid = task.get("actionId")
                    log.info("🎉 Harvested link for @%s: %s", c_name, found_url)
                    backend.submit_harvested_link(aid, found_url)
                last_inbox_check = now

        except Exception as e:
            log.error("Cloud worker loop error: %s", e)
            if "login" in str(e).lower() or "challenge" in str(e).lower() or "401" in str(e):
                cl = None  # Force re-auth on next cycle

        if run_once:
            break
        time.sleep(poll_interval)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Cloud-Native Instagram Auto-Commenter & DM Harvester")
    parser.add_argument("--server", default=os.getenv("BACKEND_URL", "https://instabot-backend-hxvu.onrender.com"))
    parser.add_argument("--token", default="admin_token_jwt")
    parser.add_argument("--interval", type=int, default=20)
    parser.add_argument("--once", action="store_true", help="Run one full poll/comment/DM cycle and exit")
    args = parser.parse_args()

    run_worker(args.server, args.token, poll_interval=args.interval, run_once=args.once)
