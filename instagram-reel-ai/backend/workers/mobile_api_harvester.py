import os
import re
import time
import logging
import urllib.request
from datetime import datetime, timezone, timedelta
import instagrapi

log = logging.getLogger("MobileHarvester")
URL_REGEX = re.compile(r"(?i)\b(?:https?://|www\.)[^\s<>{}\[\]\"']+")


def parse_iso_utc(ts_str: str):
    """Parses an ISO-8601 timestamp string into a UTC-aware datetime, or returns None."""
    if not ts_str or not isinstance(ts_str, str):
        return None
    try:
        cleaned = ts_str.strip().replace("Z", "+00:00")
        dt = datetime.fromisoformat(cleaned)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.astimezone(timezone.utc)
    except Exception:
        return None


def to_utc_datetime(ts) -> datetime:
    """Normalizes instagrapi message timestamp (datetime or epoch) to UTC-aware datetime."""
    if ts is None:
        return None
    if isinstance(ts, datetime):
        return ts.replace(tzinfo=timezone.utc) if ts.tzinfo is None else ts.astimezone(timezone.utc)
    try:
        val = float(ts)
        if val > 1e14:  # microseconds
            val /= 1e6
        elif val > 1e11:  # milliseconds
            val /= 1e3
        return datetime.fromtimestamp(val, tz=timezone.utc)
    except Exception:
        return None


def resolve_final_url(url: str, timeout: int = 8) -> str:
    """Follows HTTP redirects (e.g. manychat.com/r?..., bit.ly) to get the true destination URL."""
    if not url or not url.startswith("http"):
        return url
    try:
        req = urllib.request.Request(
            url,
            headers={
                "User-Agent": (
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
                    " (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
                )
            },
        )
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.geturl()
    except Exception as e:
        log.debug("Redirect resolve for %s: %s", url, e)
        return url


class MobileApiHarvester:
    def __init__(self, sessionid: str, ds_user_id: str = None):
        self.cl = instagrapi.Client()
        self.sessionid = sessionid
        self.ds_user_id = ds_user_id
        self._authenticated = False
        # Track (thread_id, xma_msg_id) already triggered so we don't spam the same button every poll
        self._triggered_buttons = set()

    def update_session(self, sessionid: str):
        """Re-authenticates only if sessionid changed."""
        if sessionid and sessionid != self.sessionid:
            self.sessionid = sessionid
            self._authenticated = False

    def connect(self) -> bool:
        if self._authenticated:
            return True
        try:
            log.info("📱 Connecting to Instagram Mobile API via sessionid...")
            self.cl.login_by_sessionid(self.sessionid)
            self._authenticated = True
            log.info("✅ Mobile API connected successfully!")
            return True
        except Exception as e:
            log.error("Failed to authenticate Mobile API: %s", e)
            return False

    def extract_links_from_thread(self, thread, min_time: datetime = None) -> list:
        """Extracts external URLs from messages newer than min_time (text, link items, and XMA CTA buttons)."""
        found_links = []
        for msg in thread.messages:
            if min_time:
                msg_dt = to_utc_datetime(getattr(msg, "timestamp", None))
                if msg_dt and msg_dt < min_time:
                    continue

            # 1. Plain text URLs
            if msg.text:
                for u in URL_REGEX.findall(msg.text):
                    found_links.append(u)

            # 2. Direct link item payload & XMA CTA buttons
            raw = msg.model_dump()
            link_obj = raw.get("link") or {}
            if isinstance(link_obj, dict):
                link_url = link_obj.get("url") or (link_obj.get("link_context") or {}).get("link_url")
                if link_url and link_url.startswith("http"):
                    found_links.append(link_url)

            generic_xmas = (raw.get("raw_xma") or {}).get("generic_xma") or []
            for xma in generic_xmas:
                target = xma.get("target_url")
                if target and target.startswith("http"):
                    found_links.append(target)

                cta_buttons = xma.get("cta_buttons") or []
                for btn in cta_buttons:
                    action_url = btn.get("action_url")
                    if action_url and action_url.startswith("http"):
                        found_links.append(action_url)

        # Filter out internal Instagram/Facebook URLs and strip trailing punctuation
        clean_links = []
        for u in found_links:
            u_clean = u.strip().rstrip(".,;:!?)\"'")
            low = u_clean.lower()
            if u_clean and not any(ig in low for ig in ["instagram.com", "cdninstagram.com", "facebook.com", "fb.me", "threads.net"]):
                clean_links.append(u_clean)

        return clean_links

    def _already_sent_after(self, thread, xma_msg_id: str, button_title: str) -> bool:
        """Checks if we already sent button_title after the given XMA message."""
        if (str(thread.id), str(xma_msg_id)) in self._triggered_buttons:
            return True
        # thread.messages is newest-first; messages before xma_msg_id are newer
        target_low = button_title.strip().lower()
        for msg in thread.messages:
            if str(msg.id) == str(xma_msg_id):
                break
            if msg.is_sent_by_viewer and msg.text and msg.text.strip().lower() == target_low:
                return True
        return False

    def process_thread_for_manychat(self, thread_id: str, creator_name: str = "", min_time: datetime = None) -> str:
        """
        Inspects thread:
        1. If final link (newer than min_time) is already present, returns it.
        2. If postback / quick-reply CTA button is present and not yet triggered:
           dispatches button title, waits 5s, refreshes thread, and extracts the resulting resource URL.
        """
        if not self.connect():
            return ""

        try:
            thread = self.cl.direct_thread(str(thread_id), amount=15)
            links = self.extract_links_from_thread(thread, min_time=min_time)
            if links:
                raw_url = links[0]
                final_url = resolve_final_url(raw_url)
                log.info("🎯 Found existing resource link in mobile thread: %s", final_url)
                return final_url

            # Look for unclicked ManyChat CTA buttons in incoming messages
            button_to_click = None
            xma_msg_id = None
            for msg in thread.messages:
                if min_time:
                    msg_dt = to_utc_datetime(getattr(msg, "timestamp", None))
                    if msg_dt and msg_dt < min_time:
                        continue
                if msg.is_sent_by_viewer:
                    continue

                raw = msg.model_dump()
                generic_xmas = (raw.get("raw_xma") or {}).get("generic_xma") or []
                for xma in generic_xmas:
                    cta_buttons = xma.get("cta_buttons") or []
                    for btn in cta_buttons:
                        title = btn.get("title")
                        cta_type = btn.get("cta_type")
                        if title and cta_type in ("postback", "quick_reply", "text"):
                            button_to_click = title.strip()
                            xma_msg_id = msg.id
                            break
                    if button_to_click:
                        break
                if button_to_click:
                    break

            if button_to_click and xma_msg_id:
                if self._already_sent_after(thread, xma_msg_id, button_to_click):
                    log.debug("Already triggered '%s' for XMA %s; waiting for ManyChat reply...", button_to_click, xma_msg_id)
                    return ""

                log.info("🤖 Discovered ManyChat CTA button: '%s' in thread for @%s", button_to_click, creator_name)
                log.info("⚡ Triggering button by sending exact text via Mobile API...")
                self.cl.direct_send(button_to_click, thread_ids=[str(thread_id)])
                self._triggered_buttons.add((str(thread_id), str(xma_msg_id)))
                time.sleep(5)

                # Refresh thread to receive ManyChat's automated link response
                thread_updated = self.cl.direct_thread(str(thread_id), amount=10)
                updated_links = self.extract_links_from_thread(thread_updated, min_time=min_time)
                if updated_links:
                    raw_url = updated_links[0]
                    final_url = resolve_final_url(raw_url)
                    log.info("🎉 Received resource URL from ManyChat: %s", final_url)
                    return final_url
            else:
                log.debug("No unclicked CTA buttons found in thread %s", thread_id)

        except Exception as e:
            log.warning("Mobile thread processing error for %s: %s", thread_id, e)
            if "login" in str(e).lower() or "challenge" in str(e).lower():
                self._authenticated = False

        return ""

    def harvest_waiting_tasks(self, waiting_tasks: list) -> list:
        """
        Checks top active threads for all waiting tasks.
        Returns list of (task, harvested_url).
        """
        if not self.connect() or not waiting_tasks:
            return []

        harvested = []
        remaining_tasks = list(waiting_tasks)
        try:
            threads = self.cl.direct_threads(amount=10)
            for t in threads:
                if not remaining_tasks:
                    break

                thread_title = (t.thread_title or "").lower()
                participants = [u.username.lower() for u in t.users]

                matched_task = None
                for task in remaining_tasks:
                    c_name = (task.get("creatorUsername") or "").strip().lower().lstrip("@")
                    if c_name and (c_name in thread_title or any(c_name in p for p in participants)):
                        matched_task = task
                        break

                # Safe fallback when creatorUsername is missing: only match if there is 1 task
                # AND this thread has activity newer than the task's createdAt (with 2-min buffer).
                if not matched_task and len(remaining_tasks) == 1:
                    candidate = remaining_tasks[0]
                    c_name = (candidate.get("creatorUsername") or "").strip()
                    if not c_name:
                        task_dt = parse_iso_utc(candidate.get("createdAt"))
                        latest_msg_dt = to_utc_datetime(getattr(t.messages[0], "timestamp", None)) if t.messages else None
                        if task_dt and latest_msg_dt and latest_msg_dt >= (task_dt - timedelta(minutes=2)):
                            matched_task = candidate

                if matched_task:
                    c_name = matched_task.get("creatorUsername") or "creator"
                    task_dt = parse_iso_utc(matched_task.get("createdAt"))
                    min_time = (task_dt - timedelta(minutes=2)) if task_dt else None
                    log.info("🔍 Checking mobile direct thread for @%s (Thread: %s)...", c_name, t.id)
                    found_url = self.process_thread_for_manychat(t.id, c_name, min_time=min_time)
                    if found_url:
                        harvested.append((matched_task, found_url))
                        remaining_tasks.remove(matched_task)

        except Exception as e:
            log.warning("Error fetching mobile threads: %s", e)

        return harvested
