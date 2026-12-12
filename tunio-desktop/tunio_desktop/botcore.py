"""The Discord bot's queue, filters and text helpers (no Discord code here, so it can be tested on its own)."""
from __future__ import annotations

import random
import re

from .core import Track

# Audio filters (FFmpeg -af). "rate" = how fast the song plays, so the position stays right.
FILTERS: dict[str, dict] = {
    "off":       {"label": "Off", "af": "", "rate": 1.0},
    "bassboost": {"label": "Bass boost", "af": "bass=g=9:f=110:w=0.6,alimiter=limit=0.95", "rate": 1.0},
    "nightcore": {"label": "Nightcore", "af": "aresample=48000,asetrate=60000,aresample=48000", "rate": 1.25},
    "vaporwave": {"label": "Vaporwave", "af": "aresample=48000,asetrate=38400,aresample=48000", "rate": 0.8},
    "slowed":    {"label": "Slowed + reverb", "af": "aresample=48000,asetrate=42240,aresample=48000,aecho=0.8:0.85:60|90:0.25|0.18", "rate": 0.88},
    "8d":        {"label": "8D", "af": "apulsator=hz=0.08:amount=0.8", "rate": 1.0},
    "karaoke":   {"label": "Karaoke", "af": "stereotools=mlev=0.015625", "rate": 1.0},
    "tremolo":   {"label": "Tremolo", "af": "tremolo=f=5:d=0.6", "rate": 1.0},
    "vibrato":   {"label": "Vibrato", "af": "vibrato=f=6:d=0.4", "rate": 1.0},
    "speed":     {"label": "Speed x1.25", "af": "atempo=1.25", "rate": 1.25},
}

LOOP_MODES = ("off", "track", "queue")


class Queue:
    """Songs of one server. `pos` is the song playing now; songs before it are the history (for /previous)."""

    HISTORY = 50

    def __init__(self):
        self.items: list[Track] = []
        self.pos = -1
        self.loop = "off"
        self.autoplay = False

    @property
    def current(self) -> Track | None:
        return self.items[self.pos] if 0 <= self.pos < len(self.items) else None

    @property
    def upcoming(self) -> list[Track]:
        return self.items[self.pos + 1:]

    @property
    def history(self) -> list[Track]:
        return self.items[:max(self.pos, 0)]

    def add(self, tracks: list[Track], next_up: bool = False) -> int:
        """Adds songs at the end (or right after the current song). Returns where the first one landed (1 = next)."""
        at = self.pos + 1 if next_up else len(self.items)
        at = max(at, self.pos + 1, 0)
        self.items[at:at] = tracks
        return at - self.pos

    def advance(self, manual: bool = False) -> Track | None:
        """Moves to the next song. `manual` = /skip, which skips even when one song loops."""
        if self.loop == "track" and not manual and self.current:
            return self.current
        if self.pos + 1 < len(self.items):
            self.pos += 1
        elif self.loop == "queue" and self.items:
            self.pos = 0
        else:
            self.pos = len(self.items)  # finished: nothing playing, history kept
            return None
        self._trim()
        return self.current

    def previous(self) -> Track | None:
        if self.pos <= 0:
            return None
        self.pos -= 1
        return self.current

    def jump(self, n: int) -> Track:
        """Plays the n-th upcoming song now (1 = next), skipping the ones before it."""
        if not 1 <= n <= len(self.upcoming):
            raise IndexError(n)
        self.pos += n
        self._trim()
        return self.current

    def remove(self, n: int) -> Track:
        if not 1 <= n <= len(self.upcoming):
            raise IndexError(n)
        return self.items.pop(self.pos + n)

    def move(self, a: int, b: int) -> Track:
        up = len(self.upcoming)
        if not (1 <= a <= up and 1 <= b <= up):
            raise IndexError(a)
        t = self.items.pop(self.pos + a)
        self.items.insert(self.pos + b, t)
        return t

    def shuffle(self, rng=random):
        rest = self.upcoming
        rng.shuffle(rest)
        self.items[self.pos + 1:] = rest

    def clear(self):
        del self.items[self.pos + 1:]

    def reset(self):
        self.items, self.pos = [], -1

    def dedupe(self) -> int:
        seen, keep = {t.id for t in self.items[:self.pos + 1]}, []
        for t in self.upcoming:
            if t.id not in seen:
                seen.add(t.id)
                keep.append(t)
        removed = len(self.upcoming) - len(keep)
        self.items[self.pos + 1:] = keep
        return removed

    def _trim(self):
        extra = self.pos - self.HISTORY
        if extra > 0:
            del self.items[:extra]
            self.pos -= extra


def fmt_time(sec: float | int | None) -> str:
    sec = int(sec or 0)
    h, m, s = sec // 3600, sec % 3600 // 60, sec % 60
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"


def parse_time(text: str) -> int:
    """'83', '1:23', '1:02:03', '1m23s' -> seconds."""
    t = text.strip().lower()
    if re.fullmatch(r"\d+(:\d{1,2}){0,2}", t):
        total = 0
        for part in t.split(":"):
            total = total * 60 + int(part)
        return total
    m = re.fullmatch(r"(?:(\d+)h)?\s*(?:(\d+)m)?\s*(?:(\d+)s?)?", t)
    if m and any(m.groups()):
        h, mi, s = (int(x or 0) for x in m.groups())
        return h * 3600 + mi * 60 + s
    raise ValueError(text)


def bar(pos: float, total: float, width: int = 14) -> str:
    if not total:
        return "▬" * width
    i = min(width - 1, int(pos / total * width))
    return "▬" * i + "●" + "▬" * (width - 1 - i)


def lyric_pages(text: str, size: int = 3900) -> list[str]:
    """Splits lyrics into embed-sized pages, on line breaks."""
    pages, cur = [], ""
    for line in text.splitlines():
        if len(cur) + len(line) + 1 > size and cur:
            pages.append(cur.rstrip())
            cur = ""
        cur += line + "\n"
    if cur.strip():
        pages.append(cur.rstrip())
    return pages


def current_line(synced: list | None, pos: float) -> int:
    """Index of the synced lyric line at `pos` seconds (-1 before the first)."""
    i = -1
    for k, row in enumerate(synced or []):
        if row[0] <= pos:
            i = k
        else:
            break
    return i
