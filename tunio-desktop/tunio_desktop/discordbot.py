"""Tunio for Discord: a music bot that runs on the Tunio home server (Raspberry Pi).

It finds songs with Tunio's engine (YouTube, SoundCloud, Spotify, TikTok links and playlists) and plays them
through the home server's /audio, so every song it plays is kept on the Pi and starts instantly the next time.

Run:  python -m tunio_desktop.discordbot                 (token in <data dir>/bot.json, or TUNIO_BOT_TOKEN)
      echo TOKEN | python -m tunio_desktop.discordbot --set-token
"""
from __future__ import annotations

import asyncio
import json
import logging
import os
import sys
import urllib.request
from urllib.parse import quote

import discord
from discord import app_commands

from . import botcore, core, engine
from . import lyrics as lyr
from .botcore import FILTERS, LOOP_MODES, Queue, fmt_time, parse_time
from .core import Track

DATA_DIR = os.environ.get("TUNIO_DATA_DIR") or os.path.join(os.path.expanduser("~"), ".tunio-server")
BOT_FILE = os.path.join(DATA_DIR, "bot.json")
SERVER_FILE = os.path.join(DATA_DIR, "server.json")
COLOR = 0xC9B6FF
IDLE_SECONDS = 300
log = logging.getLogger("tunio.bot")


def _read(path: str) -> dict:
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def _write(path: str, data: dict):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + ".tmp"
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(data, f, indent=2)
    os.replace(tmp, path)


class Settings:
    """bot.json: the token (only on the Pi, never in the repository) and each Discord server's choices."""

    def __init__(self):
        self.data = _read(BOT_FILE)
        srv = _read(SERVER_FILE)
        self.server = self.data.get("server") or f"http://127.0.0.1:{srv.get('port', 8484)}"
        self.password = srv.get("password", "")

    @property
    def token(self) -> str:
        return os.environ.get("TUNIO_BOT_TOKEN") or self.data.get("token", "")

    def guild(self, gid: int) -> dict:
        return self.data.setdefault("guilds", {}).setdefault(str(gid), {})

    def save(self):
        _write(BOT_FILE, self.data)


def track_line(t: Track, link=True) -> str:
    name = discord.utils.escape_markdown(f"{t.title}" + (f" · {t.artist}" if t.artist else ""))[:90]
    url = t.url or t.matchedUrl
    return f"[{name}]({url})" if link and url else name


class Counted(discord.PCMVolumeTransformer):
    """Volume control + counts the 20 ms frames sent, so /nowplaying and /seek know the position."""

    def __init__(self, original, volume: float):
        super().__init__(original, volume)
        self.frames = 0

    def read(self) -> bytes:
        data = super().read()
        if data:
            self.frames += 1
        return data


class Player:
    def __init__(self, bot: "TunioBot", guild: discord.Guild):
        self.bot, self.guild = bot, guild
        prefs = bot.settings.guild(guild.id)
        self.queue = Queue()
        self.queue.autoplay = prefs.get("autoplay", False)
        self.volume = prefs.get("volume", 80) / 100
        self.filter = prefs.get("filter", "off")
        self.stay = prefs.get("stay", False)
        self.text: discord.abc.Messageable | None = None
        self.np_msg: discord.Message | None = None
        self.source: Counted | None = None
        self.offset = 0.0
        self.gen = 0
        self.idle: asyncio.Task | None = None
        self.lock = asyncio.Lock()

    # ---- state
    @property
    def vc(self) -> discord.VoiceClient | None:
        return self.guild.voice_client  # type: ignore[return-value]

    @property
    def position(self) -> float:
        if not self.source:
            return 0.0
        return self.offset + self.source.frames * 0.02 * FILTERS.get(self.filter, FILTERS["off"])["rate"]

    def remember(self, **kw):
        self.bot.settings.guild(self.guild.id).update(kw)
        self.bot.settings.save()

    # ---- playing
    async def stream_url(self, t: Track) -> str:
        target = t.download_target
        if not target:  # a Spotify song: play the same song from YouTube
            match = await asyncio.to_thread(engine.match_on_youtube, t)
            t.matchedUrl = match.url
            target = match.url
        return (f"{self.bot.settings.server}/audio?url={quote(target, safe='')}"
                f"&title={quote(t.title)}&artist={quote(t.artist or '')}")

    async def start(self, at: float = 0.0):
        """Plays the queue's current song from `at` seconds (also used by /seek and /filter)."""
        async with self.lock:
            self.gen += 1
            gen = self.gen
            vc = self.vc
            if vc and (vc.is_playing() or vc.is_paused()):
                vc.stop()
            for _ in range(5):  # skip songs that can't be found
                t = self.queue.current
                if t is None:
                    return await self._finished()
                if not vc or not vc.is_connected():
                    return
                try:
                    url = await self.stream_url(t)
                    break
                except Exception as e:  # noqa: BLE001
                    log.warning("can't play %s: %s", t.title, e)
                    await self.say(f"Couldn't find **{discord.utils.escape_markdown(t.title)}**, skipping it.")
                    self.queue.advance(manual=True)
            else:
                return
            af = FILTERS.get(self.filter, FILTERS["off"])["af"]
            before = (f'-headers "Authorization: Bearer {self.bot.settings.password}\r\n" '
                      f"-reconnect 1 -reconnect_streamed 1 -reconnect_delay_max 5")
            if at > 0:
                before += f" -ss {at:.2f}"
            audio = discord.FFmpegPCMAudio(url, before_options=before, options="-vn" + (f' -af "{af}"' if af else ""))
            self.source = Counted(audio, self.volume)
            self.offset = at
            vc.play(self.source, after=lambda err: self.bot.loop.call_soon_threadsafe(self._ended, gen, err))
            self._cancel_idle()
        if at == 0:
            await self.post_now_playing()
            self.warm()

    def _ended(self, gen: int, err):
        if gen != self.gen:
            return  # stopped on purpose (skip, seek, filter...)
        if err:
            log.warning("playback error: %s", err)
        quick = self.source is not None and self.source.frames < 50
        asyncio.create_task(self.next(failed=quick))

    async def next(self, manual=False, failed=False):
        if failed and self.queue.current:
            await self.say(f"Couldn't play **{discord.utils.escape_markdown(self.queue.current.title)}**, skipping it.")
        if self.queue.advance(manual=manual or failed) is None and self.queue.autoplay:
            await self._autoplay()
        await self.start()

    async def previous(self) -> bool:
        if self.position > 5 or not self.queue.history:
            await self.start()  # like every player: first press goes back to the start of the song
            return True
        self.queue.previous()
        await self.start()
        return True

    async def _autoplay(self):
        seed = self.queue.items[-1] if self.queue.items else None
        if not seed:
            return
        try:
            found = await asyncio.to_thread(engine.similar, seed, self.queue.items[-30:], 5)
        except Exception as e:  # noqa: BLE001
            log.warning("autoplay: %s", e)
            return
        if found:
            n = len(self.queue.items)
            self.queue.items.extend(found)
            self.queue.pos = n

    def warm(self):
        """Asks the home server to fetch the next songs now, so they start instantly."""
        urls = [t.download_target for t in self.queue.upcoming[:3] if t.download_target]
        if not urls:
            return

        def go():
            req = urllib.request.Request(f"{self.bot.settings.server}/api/warm", data=json.dumps({"urls": urls}).encode(),
                                         headers={"Authorization": f"Bearer {self.bot.settings.password}",
                                                  "Content-Type": "application/json"})
            try:
                urllib.request.urlopen(req, timeout=5).close()
            except OSError:
                pass
        asyncio.get_running_loop().run_in_executor(None, go)

    async def _finished(self):
        self.source = None
        await self.clear_buttons()
        if self.queue.items:
            await self.say("Queue finished. Add more with `/play`, or turn on `/autoplay`.")
        self._start_idle()

    async def stop(self):
        self.gen += 1
        self.queue.reset()
        if self.vc:
            self.vc.stop()
        self.source = None
        await self.clear_buttons()
        self._start_idle()

    async def restart_here(self):
        """Restarts the current song where it is (after a filter change)."""
        if self.queue.current and self.source:
            await self.start(self.position)

    def set_volume(self, v: int):
        self.volume = v / 100
        if self.source:
            self.source.volume = self.volume
        self.remember(volume=v)

    # ---- leaving when nobody listens
    def _cancel_idle(self):
        if self.idle:
            self.idle.cancel()
            self.idle = None

    def _start_idle(self, seconds: int = IDLE_SECONDS):
        self._cancel_idle()
        if self.stay:
            return

        async def wait():
            await asyncio.sleep(seconds)
            if self.vc and not (self.vc.is_playing() and self._listeners()):
                await self.say("Left the voice channel since nothing was playing. `/play` brings me back.")
                await self.leave()
        self.idle = asyncio.create_task(wait())

    def _listeners(self) -> int:
        ch = self.vc.channel if self.vc else None
        return sum(1 for m in getattr(ch, "members", []) if not m.bot)

    async def leave(self):
        self._cancel_idle()
        self.gen += 1
        await self.clear_buttons()
        if self.vc:
            await self.vc.disconnect(force=True)
        self.queue.reset()
        self.source = None
        self.bot.players.pop(self.guild.id, None)

    # ---- messages
    async def say(self, text: str):
        if self.text:
            try:
                await self.text.send(embed=discord.Embed(description=text, color=COLOR))
            except discord.HTTPException:
                pass

    def now_embed(self) -> discord.Embed:
        t = self.queue.current
        if not t:
            return discord.Embed(description="Nothing is playing.", color=COLOR)
        e = discord.Embed(title=t.title[:250], url=t.url or t.matchedUrl or None, color=COLOR)
        e.set_author(name="Now playing")
        if t.artist:
            e.description = discord.utils.escape_markdown(t.artist)
        if t.thumbnail:
            e.set_thumbnail(url=t.thumbnail)
        pos = self.position
        state = "⏸" if self.vc and self.vc.is_paused() else "▶"
        e.add_field(name="​", value=f"{state} `{fmt_time(pos)}` {botcore.bar(pos, t.durationSec)} `{fmt_time(t.durationSec)}`",
                    inline=False)
        bits = [f"Volume {int(self.volume * 100)}%"]
        if self.queue.loop != "off":
            bits.append(f"Loop {self.queue.loop}")
        if self.filter != "off":
            bits.append(FILTERS[self.filter]["label"])
        if self.queue.autoplay:
            bits.append("Autoplay")
        up = self.queue.upcoming
        bits.append(f"Up next: {up[0].title[:40]}" if up else "Last song in the queue")
        e.set_footer(text=" · ".join(bits))
        return e

    async def post_now_playing(self):
        await self.clear_buttons()
        if not self.text:
            return
        try:
            self.np_msg = await self.text.send(embed=self.now_embed(), view=Controls(self))
        except discord.HTTPException:
            self.np_msg = None
        t = self.queue.current
        if t:
            await self.bot.change_presence(activity=discord.Activity(type=discord.ActivityType.listening, name=t.title[:120]))

    async def refresh(self):
        if self.np_msg:
            try:
                await self.np_msg.edit(embed=self.now_embed(), view=Controls(self))
            except discord.HTTPException:
                pass

    async def clear_buttons(self):
        msg, self.np_msg = self.np_msg, None
        if msg:
            try:
                await msg.edit(view=None)
            except discord.HTTPException:
                pass


class Controls(discord.ui.View):
    """The buttons under "Now playing"."""

    def __init__(self, player: Player):
        super().__init__(timeout=None)
        self.p = player
        paused = bool(player.vc and player.vc.is_paused())
        self.pause_btn.emoji = "▶️" if paused else "⏸️"
        self.loop_btn.style = discord.ButtonStyle.secondary if player.queue.loop == "off" else discord.ButtonStyle.success
        self.loop_btn.emoji = "🔂" if player.queue.loop == "track" else "🔁"

    async def interaction_check(self, it: discord.Interaction) -> bool:
        if not same_channel(it):
            await it.response.send_message("Join my voice channel to use the buttons.", ephemeral=True)
            return False
        return True

    @discord.ui.button(emoji="⏮️", style=discord.ButtonStyle.secondary)
    async def back_btn(self, it: discord.Interaction, _):
        await it.response.defer()
        await self.p.previous()

    @discord.ui.button(emoji="⏸️", style=discord.ButtonStyle.primary)
    async def pause_btn(self, it: discord.Interaction, _):
        vc = self.p.vc
        if vc and vc.is_paused():
            vc.resume()
        elif vc and vc.is_playing():
            vc.pause()
        await it.response.edit_message(embed=self.p.now_embed(), view=Controls(self.p))

    @discord.ui.button(emoji="⏭️", style=discord.ButtonStyle.secondary)
    async def skip_btn(self, it: discord.Interaction, _):
        await it.response.defer()
        await self.p.next(manual=True)

    @discord.ui.button(emoji="🔁", style=discord.ButtonStyle.secondary)
    async def loop_btn(self, it: discord.Interaction, _):
        q = self.p.queue
        q.loop = LOOP_MODES[(LOOP_MODES.index(q.loop) + 1) % len(LOOP_MODES)]
        await it.response.edit_message(embed=self.p.now_embed(), view=Controls(self.p))

    @discord.ui.button(emoji="⏹️", style=discord.ButtonStyle.danger)
    async def stop_btn(self, it: discord.Interaction, _):
        await it.response.defer()
        await self.p.stop()
        await self.p.say("Stopped and cleared the queue.")

    @discord.ui.button(emoji="🔀", style=discord.ButtonStyle.secondary, row=1)
    async def shuffle_btn(self, it: discord.Interaction, _):
        self.p.queue.shuffle()
        await it.response.send_message("Shuffled the queue.", ephemeral=True)

    @discord.ui.button(label="Queue", style=discord.ButtonStyle.secondary, row=1)
    async def show_queue(self, it: discord.Interaction, _):
        await it.response.send_message(embed=queue_embed(self.p, 1), ephemeral=True)

    @discord.ui.button(label="Lyrics", style=discord.ButtonStyle.secondary, row=1)
    async def show_lyrics(self, it: discord.Interaction, _):
        await send_lyrics(it, self.p, None, ephemeral=True)


class Picker(discord.ui.View):
    """/search: choose one of the results."""

    def __init__(self, tracks: list[Track], user_id: int):
        super().__init__(timeout=120)
        self.tracks, self.user_id = tracks, user_id
        sel = discord.ui.Select(placeholder="Pick a song", options=[
            discord.SelectOption(label=t.title[:100], description=(f"{t.artist} · {fmt_time(t.durationSec)}")[:100], value=str(i))
            for i, t in enumerate(tracks)])
        sel.callback = self.picked
        self.add_item(sel)

    async def picked(self, it: discord.Interaction):
        if it.user.id != self.user_id:
            return await it.response.send_message("Run `/search` yourself to pick a song.", ephemeral=True)
        t = self.tracks[int(it.data["values"][0])]  # type: ignore[index]
        await it.response.edit_message(view=None)
        await enqueue(it, [t], next_up=False, title=None)


def queue_embed(p: Player, page: int) -> discord.Embed:
    up, per = p.queue.upcoming, 10
    pages = max(1, (len(up) + per - 1) // per)
    page = min(max(page, 1), pages)
    e = discord.Embed(title="Queue", color=COLOR)
    cur = p.queue.current
    e.description = (f"**Now:** {track_line(cur)} `{fmt_time(p.position)}/{fmt_time(cur.durationSec)}`\n\n" if cur else "") + (
        "\n".join(f"`{i}.` {track_line(t)} `{fmt_time(t.durationSec)}`"
                  for i, t in enumerate(up[(page - 1) * per:page * per], start=(page - 1) * per + 1)) or "Nothing up next.")
    total = sum(t.durationSec for t in up)
    e.set_footer(text=f"Page {page}/{pages} · {len(up)} songs · {fmt_time(total)} · loop {p.queue.loop}"
                      + (" · autoplay" if p.queue.autoplay else ""))
    return e


def same_channel(it: discord.Interaction) -> bool:
    me = it.guild.voice_client if it.guild else None
    you = getattr(it.user, "voice", None)
    return bool(me and you and you.channel and you.channel.id == me.channel.id)


async def send_lyrics(it: discord.Interaction, p: Player | None, query: str | None, ephemeral=False):
    await it.response.defer(ephemeral=ephemeral, thinking=True)
    if query:
        found = await asyncio.to_thread(engine.search, "YOUTUBE", query, 1)
        t = found[0] if found else Track(id="q_" + query.lower()[:60], source="OTHER", title=query)
        playing = False
    else:
        t = p.queue.current if p else None
        playing = True
        if not t:
            return await it.followup.send("Nothing is playing. Try `/lyrics query:song name`.", ephemeral=True)
    res = await asyncio.to_thread(it.client.lyrics.get, t)  # type: ignore[attr-defined]
    if not res.get("found"):
        return await it.followup.send(f"No lyrics found for **{discord.utils.escape_markdown(t.title)}**.", ephemeral=True)
    if res.get("instrumental"):
        return await it.followup.send(f"**{discord.utils.escape_markdown(t.title)}** is instrumental.", ephemeral=ephemeral)
    if res.get("synced"):
        now = botcore.current_line(res["synced"], p.position) if playing and p else -1
        lines = [(f"**▶ {txt}**" if i == now else txt) if txt else "" for i, (_, txt) in enumerate(res["synced"])]
        text = "\n".join(lines)
    else:
        text = res.get("plain") or ""
    pages = botcore.lyric_pages(text)
    title = f"{res.get('track') or t.title}" + (f" · {res.get('artist')}" if res.get("artist") else "")
    for i, page in enumerate(pages[:4]):
        e = discord.Embed(title=title[:250] if i == 0 else None, description=page, color=COLOR)
        if i == len(pages[:4]) - 1:
            e.set_footer(text="Lyrics from LRCLIB")
        await it.followup.send(embed=e, ephemeral=ephemeral)


async def enqueue(it: discord.Interaction, tracks: list[Track], next_up: bool, title: str | None):
    bot: TunioBot = it.client  # type: ignore[assignment]
    p = await bot.connect(it)
    if not p:
        return
    first = not p.queue.current or not (p.vc and (p.vc.is_playing() or p.vc.is_paused()))
    if first and p.queue.current is None and p.queue.items:
        p.queue.reset()
    at = p.queue.add(tracks, next_up=next_up)
    if title:
        msg = f"Added **{len(tracks)}** songs from **{discord.utils.escape_markdown(title)}**"
    else:
        t = tracks[0]
        msg = f"Added {track_line(t)} `{fmt_time(t.durationSec)}`" + ("" if first else f" · #{at} in the queue")
    await it.followup.send(embed=discord.Embed(description=msg, color=COLOR))
    if first:
        if p.queue.current is None:
            p.queue.advance()
        await p.start()
    else:
        p.warm()


class TunioBot(discord.Client):
    def __init__(self, settings: Settings):
        super().__init__(intents=discord.Intents.default())
        self.settings = settings
        self.tree = app_commands.CommandTree(self)
        self.players: dict[int, Player] = {}
        self.lyrics = lyr.Lyrics(os.path.join(DATA_DIR, "bot-lyrics"))
        add_commands(self)

    async def on_ready(self):
        log.info("Logged in as %s on %d servers", self.user, len(self.guilds))
        for g in self.guilds:  # commands show up right away (a global sync can take up to an hour)
            await self._sync(g)
        await self.change_presence(activity=discord.Activity(type=discord.ActivityType.listening, name="/play"))

    async def on_guild_join(self, guild: discord.Guild):
        await self._sync(guild)

    async def _sync(self, g: discord.Guild):
        try:
            self.tree.copy_global_to(guild=g)
            await self.tree.sync(guild=g)
        except discord.HTTPException as e:
            log.warning("sync %s: %s", g.name, e)

    def player(self, guild: discord.Guild) -> Player:
        if guild.id not in self.players:
            self.players[guild.id] = Player(self, guild)
        return self.players[guild.id]

    async def connect(self, it: discord.Interaction) -> Player | None:
        voice = getattr(it.user, "voice", None)
        if not voice or not voice.channel:
            await it.followup.send("Join a voice channel first.", ephemeral=True)
            return None
        p = self.player(it.guild)
        p.text = it.channel
        if p.vc and p.vc.is_connected():
            if p.vc.channel.id != voice.channel.id:
                if p.vc.is_playing() and p._listeners():
                    await it.followup.send(f"I'm playing in {p.vc.channel.mention}. Join that channel.", ephemeral=True)
                    return None
                await p.vc.move_to(voice.channel)
        else:
            try:
                await voice.channel.connect(self_deaf=True, timeout=20)
            except Exception as e:  # noqa: BLE001
                await it.followup.send(f"Couldn't join {voice.channel.mention}: {e}", ephemeral=True)
                return None
        return p

    async def on_voice_state_update(self, member: discord.Member, before, after):
        p = self.players.get(member.guild.id)
        if not p or not p.vc:
            return
        if member.id == self.user.id and after.channel is None:  # kicked from the channel
            p.gen += 1
            p.queue.reset()
            p.source = None
            await p.clear_buttons()
            self.players.pop(member.guild.id, None)
            return
        if p._listeners() == 0:
            p._start_idle(120)
        elif not p.stay and p.vc.is_playing():
            p._cancel_idle()


def add_commands(bot: TunioBot):
    tree = bot.tree

    async def need_player(it: discord.Interaction, playing=True) -> Player | None:
        p = bot.players.get(it.guild_id or 0)
        if not p or not p.vc:
            await it.response.send_message("I'm not in a voice channel. Use `/play`.", ephemeral=True)
            return None
        if not same_channel(it):
            await it.response.send_message(f"Join {p.vc.channel.mention} to control the music.", ephemeral=True)
            return None
        if playing and not p.queue.current:
            await it.response.send_message("Nothing is playing.", ephemeral=True)
            return None
        return p

    def ok(text: str) -> discord.Embed:
        return discord.Embed(description=text, color=COLOR)

    async def find(query: str, source: str) -> tuple[list[Track], str | None]:
        if core.extract_url(query) or core.looks_like_url(query) or core.spotify_track_ids(query):
            r = await asyncio.to_thread(engine.resolve, query)
            return r.tracks, (r.title if len(r.tracks) > 1 else None)
        return (await asyncio.to_thread(engine.search, source, query, 1)), None

    async def suggest(it: discord.Interaction, current: str) -> list[app_commands.Choice[str]]:
        if len(current.strip()) < 3 or core.looks_like_url(current):
            return []
        try:
            res = await asyncio.wait_for(asyncio.to_thread(engine.search, "YOUTUBE", current, 6), 2.5)
        except Exception:  # noqa: BLE001
            return []
        return [app_commands.Choice(name=(f"{t.title} · {t.artist}" if t.artist else t.title)[:100], value=t.url)
                for t in res if t.url and len(t.url) <= 100]

    sources = [app_commands.Choice(name="YouTube", value="YOUTUBE"), app_commands.Choice(name="SoundCloud", value="SOUNDCLOUD")]

    @tree.command(description="Play a song or playlist: a name, or a YouTube / Spotify / SoundCloud / TikTok link")
    @app_commands.describe(query="Song name or link", next="Play it right after the current song", source="Where to search")
    @app_commands.choices(source=sources)
    @app_commands.autocomplete(query=suggest)
    async def play(it: discord.Interaction, query: str, next: bool = False, source: str = "YOUTUBE"):
        await it.response.defer(thinking=True)
        try:
            tracks, title = await find(query, source)
        except Exception as e:  # noqa: BLE001
            return await it.followup.send(f"Couldn't open that: {str(e)[:300]}", ephemeral=True)
        if not tracks:
            return await it.followup.send("No songs found.", ephemeral=True)
        await enqueue(it, tracks, next_up=next, title=title)

    @tree.command(description="Search and pick a song from the results")
    @app_commands.choices(source=sources)
    async def search(it: discord.Interaction, query: str, source: str = "YOUTUBE"):
        await it.response.defer(thinking=True)
        res = await asyncio.to_thread(engine.search, source, query, 10)
        if not res:
            return await it.followup.send("No songs found.", ephemeral=True)
        e = ok("\n".join(f"`{i}.` {track_line(t)} `{fmt_time(t.durationSec)}`" for i, t in enumerate(res, 1)))
        e.title = f"Results for {query[:200]}"
        await it.followup.send(embed=e, view=Picker(res, it.user.id))

    @tree.command(description="Pause the music")
    async def pause(it: discord.Interaction):
        if p := await need_player(it):
            p.vc.pause()
            await it.response.send_message(embed=ok("Paused."))
            await p.refresh()

    @tree.command(description="Resume the music")
    async def resume(it: discord.Interaction):
        if p := await need_player(it):
            p.vc.resume()
            await it.response.send_message(embed=ok("Resumed."))
            await p.refresh()

    @tree.command(description="Skip the song (or skip to a song in the queue)")
    @app_commands.describe(to="Number in /queue to jump to")
    async def skip(it: discord.Interaction, to: int | None = None):
        if p := await need_player(it):
            if to:
                try:
                    t = p.queue.jump(to)
                except IndexError:
                    return await it.response.send_message("There's no song with that number.", ephemeral=True)
                p.queue.pos -= 1
                await it.response.send_message(embed=ok(f"Skipping to {track_line(t)}"))
            else:
                await it.response.send_message(embed=ok(f"Skipped {track_line(p.queue.current)}"))
            await p.next(manual=True)

    @tree.command(description="Play the previous song")
    async def previous(it: discord.Interaction):
        if p := await need_player(it):
            await it.response.send_message(embed=ok("Going back."))
            await p.previous()

    @tree.command(description="Play the current song from the start")
    async def replay(it: discord.Interaction):
        if p := await need_player(it):
            await it.response.send_message(embed=ok("From the start."))
            await p.start(0.01)

    @tree.command(description="Go to a time in the song, like 1:23")
    async def seek(it: discord.Interaction, time: str):
        if p := await need_player(it):
            try:
                at = parse_time(time)
            except ValueError:
                return await it.response.send_message("Write the time like `1:23` or `83`.", ephemeral=True)
            dur = p.queue.current.durationSec
            if dur and at >= dur:
                return await it.response.send_message(f"The song is only {fmt_time(dur)} long.", ephemeral=True)
            await it.response.send_message(embed=ok(f"Jumped to `{fmt_time(at)}`."))
            await p.start(max(at, 0.01))

    @tree.command(description="Go forward in the song (seconds, default 10)")
    async def forward(it: discord.Interaction, seconds: int = 10):
        if p := await need_player(it):
            await it.response.send_message(embed=ok(f"+{seconds}s"))
            await p.start(max(p.position + seconds, 0.01))

    @tree.command(description="Go back in the song (seconds, default 10)")
    async def rewind(it: discord.Interaction, seconds: int = 10):
        if p := await need_player(it):
            await it.response.send_message(embed=ok(f"-{seconds}s"))
            await p.start(max(p.position - seconds, 0.01))

    @tree.command(description="Stop the music and clear the queue")
    async def stop(it: discord.Interaction):
        if p := await need_player(it, playing=False):
            await p.stop()
            await it.response.send_message(embed=ok("Stopped and cleared the queue."))

    @tree.command(description="Show the queue")
    async def queue(it: discord.Interaction, page: int = 1):
        p = bot.players.get(it.guild_id or 0)
        if not p or not p.queue.current:
            return await it.response.send_message("The queue is empty. Use `/play`.", ephemeral=True)
        await it.response.send_message(embed=queue_embed(p, page))

    @tree.command(description="Show the song that's playing")
    async def nowplaying(it: discord.Interaction):
        p = bot.players.get(it.guild_id or 0)
        if not p or not p.queue.current:
            return await it.response.send_message("Nothing is playing.", ephemeral=True)
        await p.clear_buttons()
        await it.response.send_message(embed=p.now_embed(), view=Controls(p))
        p.np_msg = await it.original_response()

    @tree.command(description="Remove a song from the queue")
    async def remove(it: discord.Interaction, number: int):
        if p := await need_player(it):
            try:
                t = p.queue.remove(number)
            except IndexError:
                return await it.response.send_message("There's no song with that number.", ephemeral=True)
            await it.response.send_message(embed=ok(f"Removed {track_line(t)}"))

    @tree.command(name="move", description="Move a song in the queue")
    @app_commands.rename(src="from", dst="to")
    async def move(it: discord.Interaction, src: int, dst: int):
        if p := await need_player(it):
            try:
                t = p.queue.move(src, dst)
            except IndexError:
                return await it.response.send_message("Those numbers aren't in the queue.", ephemeral=True)
            await it.response.send_message(embed=ok(f"Moved {track_line(t)} to #{dst}"))

    @tree.command(description="Shuffle the queue")
    async def shuffle(it: discord.Interaction):
        if p := await need_player(it):
            p.queue.shuffle()
            await it.response.send_message(embed=ok("Shuffled the queue."))
            p.warm()

    @tree.command(description="Remove every song that's up next")
    async def clear(it: discord.Interaction):
        if p := await need_player(it):
            p.queue.clear()
            await it.response.send_message(embed=ok("Cleared the songs up next."))

    @tree.command(description="Remove songs that are in the queue twice")
    async def removedupes(it: discord.Interaction):
        if p := await need_player(it):
            n = p.queue.dedupe()
            await it.response.send_message(embed=ok(f"Removed {n} duplicate{'s' if n != 1 else ''}."))

    @tree.command(description="Loop the song, the queue, or nothing")
    @app_commands.choices(mode=[app_commands.Choice(name="Off", value="off"), app_commands.Choice(name="Song", value="track"),
                                app_commands.Choice(name="Queue", value="queue")])
    async def loop(it: discord.Interaction, mode: str | None = None):
        if p := await need_player(it):
            q = p.queue
            q.loop = mode or LOOP_MODES[(LOOP_MODES.index(q.loop) + 1) % len(LOOP_MODES)]
            await it.response.send_message(embed=ok({"off": "Loop off.", "track": "Looping this song.", "queue": "Looping the queue."}[q.loop]))
            await p.refresh()

    @tree.command(description="Keep playing similar songs when the queue ends")
    async def autoplay(it: discord.Interaction, on: bool | None = None):
        if p := await need_player(it, playing=False):
            p.queue.autoplay = (not p.queue.autoplay) if on is None else on
            p.remember(autoplay=p.queue.autoplay)
            await it.response.send_message(embed=ok("Autoplay on: similar songs play after the queue." if p.queue.autoplay else "Autoplay off."))
            await p.refresh()

    @tree.command(description="Change the volume (0 to 150)")
    async def volume(it: discord.Interaction, percent: app_commands.Range[int, 0, 150]):
        if p := await need_player(it, playing=False):
            p.set_volume(percent)
            await it.response.send_message(embed=ok(f"Volume {percent}%"))
            await p.refresh()

    @tree.command(name="filter", description="Audio effects: bass boost, nightcore, 8D...")
    @app_commands.choices(effect=[app_commands.Choice(name=v["label"], value=k) for k, v in FILTERS.items()])
    async def filter_(it: discord.Interaction, effect: str):
        if p := await need_player(it, playing=False):
            p.filter = effect
            p.remember(filter=effect)
            await it.response.send_message(embed=ok(f"Effect: **{FILTERS[effect]['label']}**"))
            await p.restart_here()

    @tree.command(description="Lyrics of the song that's playing, or of any song")
    async def lyrics(it: discord.Interaction, query: str | None = None):
        await send_lyrics(it, bot.players.get(it.guild_id or 0), query)

    @tree.command(description="Join your voice channel")
    async def join(it: discord.Interaction):
        await it.response.defer()
        if p := await bot.connect(it):
            await it.followup.send(embed=ok(f"Joined {p.vc.channel.mention}."))
            if not p.queue.current:
                p._start_idle()

    @tree.command(description="Leave the voice channel")
    async def leave(it: discord.Interaction):
        if p := await need_player(it, playing=False):
            await p.leave()
            await it.response.send_message(embed=ok("Bye!"))

    @tree.command(name="247", description="Stay in the voice channel, even when nothing plays")
    async def stay(it: discord.Interaction, on: bool | None = None):
        if p := await need_player(it, playing=False):
            p.stay = (not p.stay) if on is None else on
            p.remember(stay=p.stay)
            if p.stay:
                p._cancel_idle()
            await it.response.send_message(embed=ok("24/7 on: I'll stay in the channel." if p.stay else "24/7 off."))

    @tree.command(name="help", description="Everything Tunio can do")
    async def help_(it: discord.Interaction):
        e = discord.Embed(title="Tunio", color=COLOR, description=(
            "**Play** `/play` `/search` · `/play next:True` puts it next\n"
            "**Control** `/pause` `/resume` `/skip` `/previous` `/replay` `/seek` `/forward` `/rewind` `/stop`\n"
            "**Queue** `/queue` `/nowplaying` `/remove` `/move` `/shuffle` `/clear` `/removedupes` `/skip to:`\n"
            "**Modes** `/loop` `/autoplay` `/volume` `/filter` `/247`\n"
            "**Other** `/lyrics` `/join` `/leave`\n\n"
            "Links from YouTube, YouTube Music, Spotify, SoundCloud and TikTok work, playlists and albums too. "
            "Songs are kept on the Tunio home server, so they start instantly the next time."))
        await it.response.send_message(embed=e, ephemeral=True)


def main(argv: list[str] | None = None):
    argv = sys.argv[1:] if argv is None else argv
    settings = Settings()
    if "--set-token" in argv:
        token = sys.stdin.readline().strip()
        if not token:
            sys.exit("No token given.")
        settings.data["token"] = token
        settings.save()
        print("Saved the bot token.")
        return
    if "--has-token" in argv:
        sys.exit(0 if settings.token else 1)
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    if not settings.token:
        sys.exit(f"No bot token. Run:  echo YOUR_TOKEN | python -m tunio_desktop.discordbot --set-token  (saved in {BOT_FILE})")
    if not settings.password:
        log.warning("No home server settings found in %s; songs won't play.", SERVER_FILE)
    TunioBot(settings).run(settings.token, log_handler=None)


if __name__ == "__main__":
    main()
