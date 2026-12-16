"""Resolve an Instagram Reel/Post media & thumbnail CDN URL via instagrapi mobile API."""
import json
import os
import sys
import instagrapi


def main() -> int:
    session_id = (os.getenv("IG_THUMB_SESSIONID") or "").strip()
    target_url = (sys.argv[1] if len(sys.argv) > 1 else "").strip()
    media_id = (sys.argv[2] if len(sys.argv) > 2 else "").strip()
    if not session_id or (not target_url and not media_id):
        return 1

    cl = instagrapi.Client()
    device_file = os.getenv("WORKER_DEVICE_FILE", "/tmp/ig_worker_device.json")
    if os.path.exists(device_file):
        try:
            cl.load_settings(device_file)
        except Exception:
            pass
    cl.login_by_sessionid(session_id)

    pk = None
    if target_url:
        try:
            pk = cl.media_pk_from_url(target_url)
        except Exception:
            pk = None
    if not pk and media_id:
        pk = media_id
    if not pk:
        return 1

    info = cl.media_info(pk)
    thumb = getattr(info, "thumbnail_url", None)
    video_url = getattr(info, "video_url", None)
    resources = getattr(info, "resources", None) or []
    if not thumb and resources:
        thumb = getattr(resources[0], "thumbnail_url", None)
    if not video_url and resources:
        for res in resources:
            cand = getattr(res, "video_url", None)
            if cand:
                video_url = cand
                break

    caption = getattr(info, "caption_text", None) or ""
    user_obj = getattr(info, "user", None)
    creator = getattr(user_obj, "username", None) if user_obj else ""

    if not thumb and not video_url and not caption:
        return 2

    print(json.dumps({
        "thumbnailUrl": str(thumb) if thumb else "",
        "videoUrl": str(video_url) if video_url else "",
        "caption": caption,
        "creatorUsername": str(creator) if creator else "",
    }))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
