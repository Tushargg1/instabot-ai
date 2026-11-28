import os
import re
import time
import logging
import urllib.request
import instagrapi

log = logging.getLogger("MobileHarvester")
URL_REGEX = re.compile(r"(?i)\b(?:https?://|www\.)[^\s<>{}\[\]\"']+")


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

    def extract_links_from_thread(self, thread) -> list:
        """Extracts all external URLs from messages, text, and XMA CTA buttons."""
        found_links = []
        for msg in thread.messages:
            # 1. Plain text URLs
            if msg.text:
                for u in URL_REGEX.findall(msg.text):
                    found_links.append(u)

            # 2. XMA and CTA buttons
            raw = msg.model_dump()
            generic_xmas = (raw.get("raw_xma") or {}).get("generic_xma") or []
            for xma in generic_xmas:
                # Direct target_url or preview_url
                target = xma.get("target_url")
                if target and target.startswith("http"):
                    found_links.append(target)

                # CTA buttons (e.g. ManyChat 'Access Resources' / 'Open Link')
                cta_buttons = xma.get("cta_buttons") or []
                for btn in cta_buttons:
                    action_url = btn.get("action_url")
                    if action_url and action_url.startswith("http"):
                        found_links.append(action_url)

        # Filter out internal Instagram/Facebook URLs
        clean_links = []
        for u in found_links:
            u_clean = u.strip()
            low = u_clean.lower()
            if not any(ig in low for ig in ["instagram.com", "cdninstagram.com", "facebook.com", "fb.me", "threads.net"]):
                clean_links.append(u_clean)

        return clean_links

    def process_thread_for_manychat(self, thread_id: str, creator_name: str = "") -> str:
        """
        Inspects thread:
        1. If final link is already present, returns it.
        2. If postback / quick-reply CTA button is present (e.g. 'Click for resource', 'Send Link'):
           dispatches button title, waits 4s, refreshes thread, and extracts the resulting resource URL.
        """
        if not self.connect():
            return ""

        try:
            thread = self.cl.direct_thread(str(thread_id), amount=15)
            links = self.extract_links_from_thread(thread)
            if links:
                raw_url = links[0]
                final_url = resolve_final_url(raw_url)
                log.info("🎯 Found existing resource link in mobile thread: %s", final_url)
                return final_url

            # Look for unclicked ManyChat CTA buttons in incoming messages
            button_to_click = None
            for msg in thread.messages:
                # Ignore messages sent by ourselves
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
                            break
                    if button_to_click:
                        break
                if button_to_click:
                    break

            if button_to_click:
                log.info("🤖 Discovered ManyChat CTA button: '%s' in thread for @%s", button_to_click, creator_name)
                log.info("⚡ Triggering button by sending exact text via Mobile API...")
                self.cl.direct_send(button_to_click, thread_ids=[str(thread_id)])
                time.sleep(5)

                # Refresh thread to receive ManyChat's automated link response
                thread_updated = self.cl.direct_thread(str(thread_id), amount=10)
                updated_links = self.extract_links_from_thread(thread_updated)
                if updated_links:
                    raw_url = updated_links[0]
                    final_url = resolve_final_url(raw_url)
                    log.info("🎉 Received resource URL from ManyChat: %s", final_url)
                    return final_url
            else:
                log.debug("No unclicked CTA buttons found in thread %s", thread_id)

        except Exception as e:
            log.warning("Mobile thread processing error for %s: %s", thread_id, e)

        return ""

    def harvest_waiting_tasks(self, waiting_tasks: list) -> list:
        """
        Checks top active threads for all waiting tasks.
        Returns list of (task, harvested_url).
        """
        if not self.connect() or not waiting_tasks:
            return []

        harvested = []
        try:
            threads = self.cl.direct_threads(amount=10)
            for t in threads:
                thread_title = (t.thread_title or "").lower()
                participants = [u.username.lower() for u in t.users]

                matched_task = None
                for task in waiting_tasks:
                    c_name = (task.get("creatorUsername") or "").lower().lstrip("@")
                    if c_name and (c_name in thread_title or any(c_name in p for p in participants)):
                        matched_task = task
                        break

                if not matched_task and len(waiting_tasks) == 1:
                    matched_task = waiting_tasks[0]

                if matched_task:
                    c_name = matched_task.get("creatorUsername") or "creator"
                    log.info("🔍 Checking mobile direct thread for @%s (Thread: %s)...", c_name, t.id)
                    found_url = self.process_thread_for_manychat(t.id, c_name)
                    if found_url:
                        harvested.append((matched_task, found_url))

        except Exception as e:
            log.warning("Error fetching mobile threads: %s", e)

        return harvested
