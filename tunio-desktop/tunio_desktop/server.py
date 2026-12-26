"""Local web server between the window (HTML UI) and the engine. Listens on 127.0.0.1 only and requires a
random token, so websites open in your browser can't talk to it."""
from __future__ import annotations

import json
import mimetypes
import os
import sys

VIDEO_DIR = os.environ.get("TUNIO_VIDEO_DIR", os.path.join(os.path.expanduser("~"), "Movies" if sys.platform == "darwin" else "Videos", "Tunio"))


def open_folder(path: str):
    """Shows a folder in Explorer (Windows) or Finder (macOS)."""
    os.makedirs(path, exist_ok=True)
    if os.name == "nt":
        os.startfile(path)  # noqa: S606 - the user's own folder
    else:
        import subprocess
        subprocess.Popen(["open" if sys.platform == "darwin" else "xdg-open", path])  # noqa: S603
import re
import secrets
import shutil
import threading
import traceback
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, urlparse

from . import engine
from .core import Track
from .library import Library
from .artwork import Artwork
from .lyrics import Lyrics
from .wordsync import WordSync

# In Tunio.exe the UI files are unpacked next to this module (PyInstaller --add-data ...;tunio_desktop/web).
WEB_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "web")


def _tracks(body, key="tracks") -> list[Track]:
    return [Track.from_dict(t) for t in body.get(key) or []]


class Api:
    def __init__(self, lib: Library, lyrics: Lyrics | None = None):
        self.lib = lib
        if lyrics is None:
            from .paths import CACHE_DIR
            lyrics = Lyrics(os.path.join(CACHE_DIR, "lyrics"))
        self.lyrics = lyrics
        from .paths import CACHE_DIR
        self.art = Artwork(os.path.join(CACHE_DIR, "artwork.json"))
        self.words = WordSync(os.path.join(CACHE_DIR, "lyrics"))
        self._art_busy = threading.Lock()
        from . import video
        from .engine import TOOLS_DIR
        self.video = video
        self.videos = video.Jobs(VIDEO_DIR, TOOLS_DIR)

    def refresh_artwork(self, broken: dict[str, str] | None = None):
        """In the background: finds covers for library songs that need one (or whose image failed to load)."""
        def run():
            with self._art_busy:
                todo = self.lib.needs_artwork()
                for tid, url in (broken or {}).items():
                    t = self.lib.track(tid)
                    if t:
                        todo.append(t)
                for i in range(0, len(todo), 12):  # save in small batches, so covers appear as they're found
                    batch = todo[i:i + 12]
                    urls = list(self.art.pool.map(lambda t: self._cover(t, (broken or {}).get(t.id)), batch))
                    self.lib.set_artwork({t.id: u for t, u in zip(batch, urls)})
        threading.Thread(target=run, daemon=True, name="artwork-refresh").start()

    def _cover(self, t: Track, broken: str | None):
        try:
            return self.art.get(t, broken)
        except Exception:  # noqa: BLE001
            return None

    def discord(self, sub: str, body: dict):
        """Talks to your Discord bot's Tunio remote (remote.js in the bot): state, playlists and commands."""
        st = self.lib.settings
        base = str(body.pop("_url", None) or st.get("discordUrl") or "").strip().rstrip("/")
        key = str(body.pop("_key", None) or st.get("discordKey") or "").strip()
        if not base:
            raise ValueError("Connect your Discord bot first")
        if not base.startswith(("http://", "https://")):
            base = "http://" + base
        if sub in ("state", "test"):
            req, wait = urllib.request.Request(f"{base}/api/state?guild={quote(body.get('guildId') or '')}"), 8
        elif sub == "playlist":
            req, wait = urllib.request.Request(f"{base}/api/playlist?guild={quote(body.get('guildId') or '')}&name={quote(body.get('name') or '')}"), 8
        elif sub == "command":
            req = urllib.request.Request(f"{base}/api/command", data=json.dumps(body).encode(), method="POST",
                                         headers={"Content-Type": "application/json"})
            wait = 120  # joining a voice channel and finding a song can take a while
        else:
            raise KeyError(sub)
        req.add_header("Authorization", f"Bearer {key}")
        try:
            with urllib.request.urlopen(req, timeout=wait) as r:  # noqa: S310 - the address you typed in Settings
                return json.loads(r.read() or b"{}")
        except urllib.error.HTTPError as e:
            try:
                msg = json.loads(e.read() or b"{}").get("error")
            except ValueError:
                msg = None
            raise RuntimeError(msg or f"The bot answered {e.code}") from None
        except (urllib.error.URLError, TimeoutError, OSError):
            raise RuntimeError(f"Can't reach the bot at {base}. Is it running?") from None

    def handle(self, path: str, body: dict):
        lib = self.lib
        if path == "state":
            return lib.snapshot()
        if path.startswith("discord/"):
            return self.discord(path[8:], body)
        if path == "search":
            return {"title": None, "tracks": [t.to_dict() for t in engine.search(body.get("source", "YOUTUBE"), body["q"])]}
        if path == "resolve":
            return engine.resolve(body["text"]).to_dict()
        if path == "prepare":
            return self.prepare(Track.from_dict(body["track"]), prefetch=bool(body.get("prefetch")), retry=bool(body.get("retry")))
        if path == "artwork":  # covers for songs on screen (e.g. a Spotify playlist being imported)
            tracks = _tracks(body)[:24]
            art = self.art.many(tracks)
            self.lib.set_artwork({t.id: art.get(t.id) for t in tracks if self.lib.track(t.id)})
            return {"art": art}
        if path == "artwork/refresh":
            self.refresh_artwork({k: v for k, v in (body.get("broken") or {}).items() if isinstance(k, str)})
            return {"ok": True}
        if path == "lyrics":
            return self.lyrics.get(Track.from_dict(body["track"]))
        if path == "lyrics/words":  # only when Word or 3D mode is on
            t = Track.from_dict(body["track"])
            return self.words.get(t, self.lyrics.get(t))
        if path == "similar":
            sim = engine.similar(Track.from_dict(body["track"]), _tracks(body, "exclude"), int(body.get("max", 10)))
            return {"tracks": [t.to_dict() for t in sim]}
        if path == "like":
            lib.toggle_like(Track.from_dict(body["track"]))
        elif path == "recent":
            lib.add_recent(Track.from_dict(body["track"]))
        elif path == "playlist/create":
            return lib.create_playlist(body.get("name", ""), _tracks(body), body.get("sourceUrl"), body.get("cover"))
        elif path == "playlist/add":
            lib.add_to_playlist(body["id"], _tracks(body))
        elif path == "playlist/remove":
            lib.remove_from_playlist(body["id"], body["trackId"])
        elif path == "playlist/rename":
            lib.rename_playlist(body["id"], body["name"])
        elif path == "playlist/delete":
            lib.delete_playlist(body["id"])
        elif path == "download":
            lib.download_all(_tracks(body))
        elif path == "download/cancel":
            lib.cancel_downloads()
        elif path == "video/cancel":
            self.videos.cancel_all()
        elif path == "download/remove":
            lib.remove_download(Track.from_dict(body["track"]))
        elif path == "settings":
            lib.save_settings(**{k: v for k, v in body.items() if k in ("autoplay", "volume", "video", "videoHeight", "videoSubs", "discordUrl", "discordKey", "discord",
                                                                            "theme", "accent", "brightness", "plugins", "themes", "winTheme", "winSearchSource")})
        elif path == "video/preview":  # the looping clip under the cover (video mode)
            return self.video.preview(body["track"]) or {}
        elif path == "video/download":
            st = lib.settings
            return {"id": self.videos.start(body["track"], int(body.get("height") or st.get("videoHeight") or 720),
                                            body.get("subs", st.get("videoSubs", "")))}
        elif path == "video/status":
            return {"jobs": self.videos.all()}
        elif path == "video/open-folder":
            open_folder(VIDEO_DIR)
        elif path == "cache":
            return {"bytes": lib.cache_size()}
        elif path == "cache/clear":
            lib.clear_cache()
        elif path == "open-folder":
            from .paths import OFFLINE_DIR
            open_folder(OFFLINE_DIR)
        else:
            raise KeyError(path)
        return {"ok": True}

    def prepare(self, t: Track, prefetch: bool = False, retry: bool = False) -> dict:
        """Where the player should load the song from: a local file, a live stream, or (fallback) a fresh download.
        prefetch=True warms up the next song in the queue (not added to "Recently played")."""
        if not prefetch:
            self.lib.add_recent(t)
        if self.lib.local_file(t):
            return {"src": f"/audio/{t.id}", "kind": "file"}
        if retry:  # the stream didn't start: fetch the whole song instead (slower, but it always works)
            self.lib.forget_stream(t.id)
            self.lib.ensure(t)
            return {"src": f"/audio/{t.id}", "kind": "file"}
        info = self.lib.stream(t)
        if info:
            return {"src": f"/stream/{t.id}", "kind": "stream"}
        if prefetch:  # warming up only: don't download whole songs speculatively
            return {"src": None, "kind": "none"}
        self.lib.ensure(t)
        return {"src": f"/audio/{t.id}", "kind": "file"}


def make_handler(api: Api, token: str):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *a):  # quiet
            pass

        def _send(self, code, body: bytes, ctype="application/json", extra=None):
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            for k, v in (extra or {}).items():
                self.send_header(k, v)
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(body)

        def _authorized(self, q) -> bool:
            return secrets.compare_digest(self.headers.get("X-Tunio-Token", "") or (q.get("t") or [""])[0], token)

        def do_HEAD(self):
            self.do_GET()

        def do_GET(self):
            u = urlparse(self.path)
            q = parse_qs(u.query)
            if u.path.startswith(("/audio/", "/stream/")):
                if not self._authorized(q):
                    return self._send(403, b"{}")
                tid = u.path.split("/", 2)[2]
                if not re.fullmatch(r"[A-Za-z0-9_-]+", tid):
                    return self._send(400, b"{}")
                return self._audio(tid) if u.path.startswith("/audio/") else self._stream(tid)
            # Static UI files.
            rel = "index.html" if u.path in ("/", "") else u.path.lstrip("/")
            full = os.path.normpath(os.path.join(WEB_DIR, rel))
            if not full.startswith(os.path.normpath(WEB_DIR)) or not os.path.isfile(full):
                return self._send(404, b"not found", "text/plain")
            with open(full, "rb") as f:
                data = f.read()
            ctype = mimetypes.guess_type(full)[0] or "application/octet-stream"
            if ctype.startswith("text/") or ctype in ("application/javascript",):
                ctype += "; charset=utf-8"
            self._send(200, data, ctype)

        def do_POST(self):
            u = urlparse(self.path)
            if not u.path.startswith("/api/") or not self._authorized({}):
                return self._send(403, b'{"error":"forbidden"}')
            n = int(self.headers.get("Content-Length") or 0)
            try:
                body = json.loads(self.rfile.read(n) or b"{}")
                result = api.handle(u.path[5:], body)
                self._send(200, json.dumps(result).encode())
            except Exception as e:  # noqa: BLE001 - errors go back to the UI
                msg = (str(e).strip().splitlines() or [type(e).__name__])[-1].removeprefix("ERROR: ")
                if not isinstance(e, (KeyError, ValueError, RuntimeError)):
                    traceback.print_exc()
                self._send(500, json.dumps({"error": msg[:300]}).encode())

        # ---- audio

        def _audio(self, tid):
            t = api.lib.track(tid) or Track(tid, "OTHER", tid)
            path = api.lib.local_file(t)
            if not path:
                return self._send(404, b"{}")
            size = os.path.getsize(path)
            start, end = 0, size - 1
            m = re.match(r"bytes=(\d*)-(\d*)", self.headers.get("Range", ""))
            status = 200
            if m and (m.group(1) or m.group(2)):
                if m.group(1):
                    start = int(m.group(1))
                    end = int(m.group(2)) if m.group(2) else size - 1
                else:
                    start = max(0, size - int(m.group(2)))
                status = 206
            end = min(end, size - 1)
            ctype = mimetypes.guess_type(path)[0] or {"opus": "audio/ogg", "m4a": "audio/mp4", "webm": "audio/webm"}.get(
                path.rsplit(".", 1)[-1], "application/octet-stream")
            self.send_response(status)
            self.send_header("Content-Type", ctype)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(end - start + 1))
            if status == 206:
                self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            self.end_headers()
            if self.command == "HEAD":
                return
            try:
                with open(path, "rb") as f:
                    f.seek(start)
                    left = end - start + 1
                    while left > 0:
                        chunk = f.read(min(256 * 1024, left))
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                        left -= len(chunk)
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                pass

        def _stream(self, tid):
            """Proxies the YouTube/SoundCloud audio (with the headers yt-dlp says it needs), keeping seek support."""
            info = api.lib.stream_info(tid)
            if not info:
                return self._send(404, b"{}")
            headers = dict(info["headers"])
            if self.headers.get("Range"):
                headers["Range"] = self.headers["Range"]
            try:
                r = urllib.request.urlopen(urllib.request.Request(info["url"], headers=headers), timeout=20)
            except urllib.error.HTTPError as e:
                r = e
            with r:
                self.send_response(r.status)
                for h in ("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"):
                    if r.headers.get(h):
                        self.send_header(h, r.headers[h])
                self.end_headers()
                if self.command == "HEAD":
                    return
                try:
                    shutil.copyfileobj(r, self.wfile, 128 * 1024)
                except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
                    pass

    return Handler


def start(lib: Library | None = None, port: int = 0) -> tuple[ThreadingHTTPServer, str]:
    """Starts the server in the background; returns it and the URL to open (with the token)."""
    # Speed-ups that run while the window opens: load yt-dlp now, fetch Deno once if missing.
    threading.Thread(target=engine.warm_up, daemon=True).start()
    threading.Thread(target=engine.ensure_deno, daemon=True).start()
    token = secrets.token_urlsafe(24)
    api = Api(lib or Library())
    api.refresh_artwork()  # fill in missing covers (and Spotify songs that only had their playlist's cover)
    httpd = ThreadingHTTPServer(("127.0.0.1", port), make_handler(api, token))
    httpd.daemon_threads = True
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd, f"http://127.0.0.1:{httpd.server_address[1]}/?t={token}"
