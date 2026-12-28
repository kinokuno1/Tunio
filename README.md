<div align="center">

<img src="docs/images/logo.png" width="128" alt="Tunio">

# Tunio

**Your music from YouTube, SoundCloud, TikTok and Spotify — in one app, on every device.**<br>
No ads. No Premium. No Electron: native apps for Android, iPhone, Mac and Windows. Offline downloads, synced lyrics, listening together — and an optional home server that keeps every song ready.

![Android](https://img.shields.io/badge/Android-8%2B-1A1823?style=flat-square&labelColor=0E0E12&logo=android&logoColor=white)
![iPhone](https://img.shields.io/badge/iPhone-iOS%2017%2B-1A1823?style=flat-square&labelColor=0E0E12&logo=apple&logoColor=white)
![Mac](https://img.shields.io/badge/Mac-macOS%2015%2B-1A1823?style=flat-square&labelColor=0E0E12&logo=apple&logoColor=white)
![Windows](https://img.shields.io/badge/Windows-10%20%7C%2011-1A1823?style=flat-square&labelColor=0E0E12&logo=windows&logoColor=white)
![Home server](https://img.shields.io/badge/Home%20server-Raspberry%20Pi-1A1823?style=flat-square&labelColor=0E0E12&logo=raspberrypi&logoColor=white)

[**Download**](https://github.com/kinokuno1/Tunio/releases/tag/tunio-latest) · [Features](#-features) · [Screenshots](#-screenshots) · [Install](#-install) · [Home server](#-home-server) · [FAQ](#-faq)

<br>

<img src="docs/images/hero.png" alt="Tunio: home, a playlist, the player and synced lyrics" width="100%">

</div>

---

## ✨ Features

| | |
|---|---|
| 🔎 **Search or paste a link** | Songs, playlists and albums from YouTube, SoundCloud, TikTok and Spotify. Spotify songs play from their YouTube recording. |
| ⬇️ **Offline** | Download songs or whole playlists. They stay on your device. |
| 🎤 **Synced lyrics** | Line by line or **word by word**, with a 3D fly-through mode on Windows. |
| 🔀 **Smart shuffle** | Shuffle's third state slips a song you might like in every 3–5 songs. |
| 🤝 **Jam** | Listen together like Spotify Jam: one shared queue, join nearby (Bluetooth / Wi-Fi) or with a link, and play along in sync on your own phone. |
| 🎬 **Video mode** | Download the music video (360p → 4K) with subtitles. On Windows, a short looping clip plays over the cover. |
| ♾️ **Autoplay** | Similar songs are added when the queue runs low, and the next song loads in advance. |
| 🏠 **Home server** | A Raspberry Pi keeps every song you play, fills itself with the charts at night, and does the heavy lifting for your phones. |
| 🤖 **Discord bot** | Play music in your Discord voice channels from the home server: slash commands, buttons, queue, loop, autoplay, effects and lyrics. |
| 🎨 **Clean look** | Flat dark design (60-30-10), filled-in icons when selected, and small press animations everywhere. |

## 📸 Screenshots

### 🖥️ Windows

<div align="center">

<img src="docs/images/pc-home.jpg" alt="Tunio for Windows: home" width="100%">

| Search | A playlist |
|:---:|:---:|
| <img src="docs/images/pc-search.jpg" alt="Search" width="100%"> | <img src="docs/images/pc-playlist.jpg" alt="Playlist" width="100%"> |

**Lyrics in three ways:** line by line, word by word (a line slides under each word as it's sung), and 3D (fly through the words, they pop in with the song's tempo).

| Line by line | Word by word | 3D |
|:---:|:---:|:---:|
| <img src="docs/images/pc-lyrics-line.jpg" alt="Line by line" width="100%"> | <img src="docs/images/pc-lyrics-word.jpg" alt="Word by word" width="100%"> | <img src="docs/images/pc-lyrics-3d.jpg" alt="3D lyrics" width="100%"> |

| Mini player (when you minimise) | Settings: video mode, cache, offline |
|:---:|:---:|
| <img src="docs/images/pc-mini.png" alt="Mini player" width="460"> | <img src="docs/images/pc-settings.jpg" alt="Settings" width="100%"> |

</div>

### 🤖 Android

<div align="center">

<img src="docs/images/android.png" alt="Tunio for Android: home, player and settings" width="100%">

</div>

### 🤝 Jam: listen together

<div align="center">

<img src="docs/images/jam.png" alt="Jam: Jams nearby, nothing nearby, starting a Jam, and inside a Jam" width="100%">

<sub><b>Jams nearby</b> (found over Bluetooth and Wi-Fi) · <b>nothing nearby</b> · <b>starting one</b> with the + · <b>inside a Jam</b>: who's listening, where it plays, the shared queue</sub>

</div>

### 📱 iPhone

<div align="center">

<img src="docs/images/screens.png" alt="Search, library and settings" width="100%">

<br><br>

| Player | Lyrics |
|:---:|:---:|
| <img src="docs/images/player.png" width="300" alt="Player"> | <img src="docs/images/lyrics.png" width="300" alt="Synced lyrics"> |

<br>

**First launch: connect your home server in a few taps (or skip it)**

<img src="docs/images/setup.png" alt="First-launch setup" width="100%">

<br><br>

**The home server's page, in its two themes**

<img src="docs/images/server.png" alt="Home server page, Tunio and Dots themes" width="80%">

</div>

## 📥 Install

Everything is on the [**latest release**](https://github.com/kinokuno1/Tunio/releases/tag/tunio-latest).

### Android
1. Download **`Tunio-arm64.apk`** (almost every phone since 2017; if it won't install, take `Tunio-universal.apk`).
2. Open it and allow *Install unknown apps* for your browser or file app when Android asks.
3. Open Tunio and follow the short setup.

### iPhone / iPad
Tunio is sideloaded with your own Apple ID (free) using [iloader](https://iloader.app):
1. Download **`Tunio.ipa`** and install [iloader](https://github.com/nab138/iloader/releases) on your computer.
2. Plug in your iPhone, unlock it and tap **Trust**.
3. In iloader, sign in with your Apple ID and install `Tunio.ipa`.
4. On the iPhone: turn on **Settings › Privacy & Security › Developer Mode** if asked, then **Settings › General › VPN & Device Management › your Apple ID › Trust**.

> With a free Apple ID the app must be re-installed every 7 days (your library stays). Install **SideStore** from iloader to renew it over Wi-Fi.

### Windows 10 / 11
1. Download **`Tunio-windows.zip`** and unzip it anywhere (for example in Documents). Keep the whole folder together: `Tunio.exe` needs the `engine` folder next to it.
2. Double-click **Tunio.exe**. If Windows says *"Windows protected your PC"*, click **More info › Run anyway** (the app isn't code-signed).
3. Native Windows app (WinUI 3, Mica): media keys and the lock screen show the song.

### Mac
1. Download **`Tunio-mac.zip`**: one app for every Mac (Apple Silicon and Intel), macOS 15 or newer. Native SwiftUI, with Liquid Glass on macOS 26.
2. Unzip it and drag **Tunio** to **Applications**.
3. The first time macOS says it can't check the app (it isn't signed by Apple): open **System Settings › Privacy & Security** and click **Open Anyway**. Or run `xattr -dr com.apple.quarantine /Applications/Tunio.app` in Terminal.

## 🏠 Home server

Optional, but it makes everything faster: run it on a Raspberry Pi (or any always-on Linux computer).

```bash
curl -fsSL https://github.com/kinokuno1/Tunio/releases/download/tunio-latest/install-tunio-server.sh | sudo bash
```

The installer prints the server's address, its password and a QR code. In the app, **Settings › Home server › Scan its QR code** (or let the first-launch setup find it on your Wi-Fi).

- Every song played through it is kept, so the next time it starts **instantly**.
- Every night it fills itself with the playlists you list on its page (the charts by default) and updates yt-dlp.
- It hosts **Jams** and makes the MP4s for **video mode** on the phones.
- It can run a **Discord music bot** (`/play`, queue, loop, autoplay, effects, lyrics) that plays from the same cache:
  `curl -fsSL https://github.com/kinokuno1/Tunio/releases/download/tunio-latest/install-tunio-bot.sh | sudo bash`
- Use it away from home with Tailscale, or a domain (e.g. DuckDNS) behind Caddy with ports 80/443 forwarded.

More: [`tunio-desktop/server/README.md`](tunio-desktop/server/README.md).

## ❓ FAQ

<details><summary><b>Is it free? Do I need an account?</b></summary>
Yes and no. Tunio uses no account of its own. A Spotify account is only needed to import your private Spotify playlists.
</details>

<details><summary><b>Where do the lyrics come from?</b></summary>
Line lyrics from <a href="https://lrclib.net">LRCLIB</a>. Word timing from Musixmatch or NetEase, or estimated from the line times.
</details>

<details><summary><b>Why is the iPhone version faster on new songs?</b></summary>
It asks YouTube directly for the audio link, while Android and the home server use yt-dlp, which is slower but works with many more sites.
</details>

<details><summary><b>A song won't play.</b></summary>
YouTube changes things now and then. Update to the latest release (the home server updates yt-dlp by itself every night).
</details>

## 🛠️ Build from source

| Part | Folder | Built with |
|---|---|---|
| Android | [`tunio/`](tunio) | Kotlin, Jetpack Compose, Media3, yt-dlp (youtubedl-android) |
| iPhone | [`tunio-ios/`](tunio-ios) | Swift, SwiftUI, AVFoundation, YouTubeKit |
| Windows | [`tunio-desktop/`](tunio-desktop) | Python, pywebview (WebView2), yt-dlp |
| Home server | [`tunio-desktop/`](tunio-desktop) | Python (`tunio_desktop.homeserver`), Caddy optional |

Every push builds all of them on GitHub Actions and publishes them to the `tunio-latest` release. Android release builds are signed with the key in the repository's secrets (`TUNIO_KEYSTORE_B64`, `TUNIO_KEYSTORE_PASSWORD`); without them, a throwaway debug key is used.

---

<div align="center">
<sub>Screenshots show real songs for illustration; the lyrics shown are "Amazing Grace", which is in the public domain. Tunio is a personal project. It isn't affiliated with YouTube, Spotify, SoundCloud or TikTok. Respect the rights of the artists you listen to.</sub><br>
<sub>Also in this repository: <a href="app/README.md">Ma Moyenne</a>, a small Android app for Swiss school grades.</sub>
</div>
