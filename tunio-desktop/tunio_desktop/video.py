"""Video mode: music videos from YouTube as MP4 (a chosen resolution, optional subtitles), and the short looping clip
the PC app shows under the cover. Used by the PC app (locally) and by the home server (for the phones).
Joining the picture and the sound into one MP4 needs ffmpeg: the Pi has it; the PC app fetches it once."""
from __future__ import annotations

import io
import os
import re
import shutil
import sys
import threading
import time
import urllib.request
import uuid
import zipfile

from . import engine
from .core import Track

HEIGHTS = (360, 480, 720, 1080, 1440, 2160)
FFMPEG_URL = "https://github.com/yt-dlp/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip"


def target(t: Track | dict) -> str | None:
    """The video for a song: its YouTube link, its Spotify match, a TikTok, or else the top YouTube result."""
    d = t if isinstance(t, dict) else t.to_dict()
    for u in (d.get("matchedUrl"), d.get("url")):
        if u and ("youtube.com" in u or "youtu.be" in u):
            return u
    if d.get("source") == "TIKTOK" and (d.get("url") or "").startswith("http"):
        return d["url"]
    q = f"{d.get('artist', '')} - {d.get('title', '')}".strip(" -")
    return f"ytsearch1:{q} official music video" if q else None


def video_ffmpeg() -> str | None:
    """ffmpeg for videos: Tunio's own, the Mac app's packed one (imageio-ffmpeg), or one on PATH."""
    found = engine.ffmpeg_path()
    if found:
        return found
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:  # noqa: BLE001 - not installed
        return None


def ensure_ffmpeg(tools_dir: str) -> bool:
    """ffmpeg is needed to join picture + sound. Windows: downloaded once (~90 MB) next to Deno."""
    if video_ffmpeg():
        return True
    if os.name != "nt":
        return False
    os.makedirs(tools_dir, exist_ok=True)
    req = urllib.request.Request(FFMPEG_URL, headers={"User-Agent": "Tunio"})
    with urllib.request.urlopen(req, timeout=300) as r:
        data = r.read()
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        for name in z.namelist():
            base = name.rsplit("/", 1)[-1]
            if base in ("ffmpeg.exe", "ffprobe.exe"):
                tmp = os.path.join(tools_dir, base + ".tmp")
                with z.open(name) as src, open(tmp, "wb") as dst:
                    shutil.copyfileobj(src, dst)
                os.replace(tmp, os.path.join(tools_dir, base))
    return bool(engine.ffmpeg_path())


def _safe(name: str) -> str:
    return re.sub(r'[\\/:*?"<>|\x00-\x1f]+', " ", name).strip()[:90] or "video"


class Jobs:
    """Video downloads running in the background (one at a time), with their progress."""

    def __init__(self, folder: str, tools_dir: str | None = None):
        self.folder, self.tools_dir = folder, tools_dir
        self.jobs: dict[str, dict] = {}
        self.lock = threading.Lock()
        self.queue = threading.Semaphore(1)

    def start(self, track: dict, height: int, subs: str) -> str:
        jid = uuid.uuid4().hex[:12]
        job = {"id": jid, "state": "waiting", "progress": 0.0, "title": track.get("title", ""), "file": None, "error": None,
               "at": time.time()}
        with self.lock:
            self.jobs[jid] = job
            for k, j in list(self.jobs.items()):  # forget old ones
                if time.time() - j["at"] > 24 * 3600:
                    self.jobs.pop(k, None)
        threading.Thread(target=self._run, args=(job, track, int(height), subs or ""), daemon=True).start()
        return jid

    def get(self, jid: str) -> dict | None:
        with self.lock:
            j = self.jobs.get(jid)
            return dict(j) if j else None

    def all(self) -> list[dict]:
        with self.lock:
            return [dict(j) for j in self.jobs.values()]

    def cancel_all(self):
        """Cancel: the waiting videos are dropped and the one being made stops (its next progress update aborts it)."""
        with self.lock:
            for j in self.jobs.values():
                if j["state"] in ("waiting", "tools", "working"):
                    j["cancel"] = True
                    j["state"] = "cancelled"

    def _run(self, job: dict, track: dict, height: int, subs: str):
        def progress(p):
            if job.get("cancel"):
                raise RuntimeError("cancelled")
            job["progress"] = p

        with self.queue:
            if job.get("cancel"):
                return
            try:
                if self.tools_dir is not None and not video_ffmpeg():
                    job["state"] = "tools"  # fetching ffmpeg the first time
                    if not ensure_ffmpeg(self.tools_dir):
                        raise RuntimeError("ffmpeg is needed for videos")
                job["state"] = "working"
                url = target(track)
                if not url:
                    raise RuntimeError("no video found for this song")
                job["file"] = download(url, self.folder, height, subs, track, progress)
                job["state"], job["progress"] = "done", 1.0
            except Exception as e:  # noqa: BLE001 - shown to the user
                if job.get("cancel"):
                    job["state"] = "cancelled"
                    return
                msg = (str(e).strip().splitlines() or [type(e).__name__])[-1].removeprefix("ERROR: ")[:200]
                job["state"], job["error"] = "error", msg
                print("video failed:", msg, file=sys.stderr)


def download(url: str, folder: str, height: int, subs: str, track: dict, on_progress=None) -> str:
    """Downloads the video as one MP4 (picture up to `height`, best sound), with subtitles inside if asked
    ("auto" = the video's own language, else a language code like "en")."""
    os.makedirs(folder, exist_ok=True)
    h = height if height in HEIGHTS else 720
    name = _safe(f"{track.get('artist', '')} - {track.get('title', '')}".strip(" -")) + f" ({h}p)"
    parts = {}

    def hook(d):
        if on_progress and d.get("status") == "downloading":
            total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
            parts[d.get("filename")] = (d.get("downloaded_bytes") or 0, total)
            got = sum(a for a, _ in parts.values())
            tot = sum(b for _, b in parts.values()) or 1
            on_progress(min(0.99, got / tot))

    opts = {
        "format": f"bv*[height<={h}]+ba/b[height<={h}]/b",
        # H.264 first: every phone and PC decodes it in hardware, so it plays smoothly. YouTube's AV1 (its
        # default pick) is decoded in software on many phones and stutters. Only 1440p/4K, which YouTube
        # doesn't offer in H.264, fall back to VP9/AV1.
        "format_sort": [f"res:{h}", "vcodec:h264", "acodec:aac"],
        "merge_output_format": "mp4",
        "outtmpl": os.path.join(folder, name + ".%(ext)s"),
        "noplaylist": True,
        "playlist_items": "1",
        "progress_hooks": [hook],
        "overwrites": True,
    }
    if video_ffmpeg():
        opts["ffmpeg_location"] = video_ffmpeg()
    if subs:
        opts.update(writesubtitles=True, writeautomaticsub=True, subtitlesformat="srt/vtt/best",
                    subtitleslangs=[".*orig", "en"] if subs == "auto" else [subs, f"{subs}-.*"],
                    postprocessors=[{"key": "FFmpegSubtitlesConvertor", "format": "srt"}, {"key": "FFmpegEmbedSubtitle"}])
    with engine._ydl(**opts) as y:
        info = y.extract_info(url, download=True)
        if isinstance(info, dict) and info.get("entries"):
            info = next((e for e in info["entries"] if e), info)
    for d in (info or {}).get("requested_downloads") or []:
        if d.get("filepath") and os.path.exists(d["filepath"]):
            return d["filepath"]
    path = os.path.join(folder, name + ".mp4")
    if os.path.exists(path):
        return path
    raise RuntimeError("the video couldn't be saved")


def preview(track: dict, at_most: int = 480) -> dict | None:
    """A silent picture-only stream of the song's video, and where a nice 5-second part starts (the looping clip
    under the cover in the PC app). Only the clip is fetched by the player, not the whole video."""
    url = target(track)
    if not url:
        return None
    with engine._ydl(format=f"bv*[height<={at_most}][ext=mp4][vcodec^=avc1]/bv*[height<={at_most}][ext=mp4]/bv*[height<={at_most}]",
                     noplaylist=True, playlist_items="1") as y:
        info = y.extract_info(url, download=False)
        if isinstance(info, dict) and info.get("entries"):
            info = next((e for e in info["entries"] if e), None)
        info = y.sanitize_info(info or {})
    stream = info.get("url")
    if not stream:
        return None
    dur = float(info.get("duration") or 0)
    start = round(min(45.0, dur * 0.3), 1) if dur > 20 else 0.0
    return {"url": stream, "start": start, "length": 5, "headers": info.get("http_headers") or {}}
