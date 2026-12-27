import SwiftUI

// MARK: - song row

struct TrackRow: View {
    let track: Track
    let index: Int
    var playlistId: String?
    let play: () -> Void
    @ObservedObject private var player = Player.shared
    @ObservedObject private var lib = Library.shared
    @ObservedObject private var downloads = Downloads.shared
    @State private var hover = false

    private var isCurrent: Bool { player.current?.id == track.id }

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                if hover {
                    Image(systemName: isCurrent && player.isPlaying ? "pause.fill" : "play.fill").font(.system(size: 12))
                } else if isCurrent {
                    Image(systemName: "waveform").foregroundStyle(MacTheme.accent).symbolEffect(.variableColor.iterative, isActive: player.isPlaying)
                } else {
                    Text("\(index + 1)").foregroundStyle(MacTheme.faint).monospacedDigit()
                }
            }
            .frame(width: 26)
            Art(url: track.thumbnail, size: 40, corner: 5)
            VStack(alignment: .leading, spacing: 2) {
                Text(track.title).lineLimit(1).foregroundStyle(isCurrent ? MacTheme.accent : MacTheme.text)
                HStack(spacing: 6) {
                    if downloads.isOffline(track) { Image(systemName: "arrow.down.circle.fill").font(.caption).foregroundStyle(MacTheme.downloads) }
                    if let p = downloads.progress[track.id] { ProgressView(value: p).frame(width: 50).controlSize(.mini) }
                    Text(track.artist.isEmpty ? track.source.label : track.artist).font(.callout).foregroundStyle(MacTheme.muted).lineLimit(1)
                }
            }
            Spacer(minLength: 8)
            Button { lib.toggleLike(track) } label: {
                Image(systemName: lib.isLiked(track) ? "heart.fill" : "heart")
                    .foregroundStyle(lib.isLiked(track) ? MacTheme.liked : MacTheme.muted)
            }
            .buttonStyle(PressStyle())
            .opacity(hover || lib.isLiked(track) ? 1 : 0)
            Text(track.durationSec > 0 ? clock(Double(track.durationSec)) : "").font(.callout).foregroundStyle(MacTheme.faint).monospacedDigit()
                .frame(width: 48, alignment: .trailing)
            Menu { TrackMenu(track: track, playlistId: playlistId) } label: { Image(systemName: "ellipsis") }
                .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize()
                .opacity(hover ? 1 : 0)
        }
        .padding(.horizontal, 10).padding(.vertical, 5)
        .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(hover ? MacTheme.hover : .clear))
        .contentShape(Rectangle())
        .onHover { hover = $0 }
        .onTapGesture(count: 2) { play() }
        .onTapGesture { if hover && isCurrent { player.toggle() } }
        .contextMenu { TrackMenu(track: track, playlistId: playlistId) }
    }
}

struct TrackMenu: View {
    let track: Track
    var playlistId: String?
    @ObservedObject private var lib = Library.shared
    @ObservedObject private var downloads = Downloads.shared

    var body: some View {
        Button("Play") { Player.shared.play([track]) }
        Button("Play next") { Player.shared.playNext(track) }
        Button("Add to queue") { Player.shared.addToQueue(track) }
        Divider()
        Button(lib.isLiked(track) ? "Remove from Liked songs" : "Save to Liked songs") { lib.toggleLike(track) }
        Menu("Add to playlist") {
            ForEach(lib.playlists) { p in Button(p.name) { lib.add([track], to: p.id) } }
            Divider()
            Button("New playlist") { _ = lib.createPlaylist(track.title, tracks: [track]) }
        }
        if downloads.isOffline(track) {
            Button("Remove download") { downloads.remove(track) }
        } else {
            Button("Download") { downloads.download([track]) }
        }
        if VideoMode.shared.on { Button("Download video (\(VideoMode.shared.height)p)") { VideoMode.shared.download(track) } }
        if let pid = playlistId {
            Divider()
            Button("Remove from this playlist", role: .destructive) { lib.remove(track.id, from: pid) }
        }
    }
}

struct SongList: View {
    let tracks: [Track]
    var context: String?
    var playlistId: String?

    var body: some View {
        LazyVStack(spacing: 0) {
            ForEach(Array(tracks.enumerated()), id: \.element.id) { i, t in
                TrackRow(track: t, index: i, playlistId: playlistId) { Player.shared.play(tracks, at: i, context: context) }
            }
        }
    }
}

// MARK: - pages

private struct PageTitle: View {
    let text: String
    var body: some View { Text(text).font(.system(size: 30, weight: .bold)).foregroundStyle(MacTheme.text) }
}

struct HomePage: View {
    @EnvironmentObject private var nav: Nav
    @ObservedObject private var lib = Library.shared
    @ObservedObject private var downloads = Downloads.shared

    private var greeting: String {
        let h = Calendar.current.component(.hour, from: Date())
        return h < 5 ? "Good evening" : h < 12 ? "Good morning" : h < 18 ? "Good afternoon" : "Good evening"
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                PageTitle(text: greeting)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 220), spacing: 10)], spacing: 10) {
                    tile("Liked songs", Art(url: nil, size: 52, corner: 8, icon: "heart.fill", tint: MacTheme.liked)) { nav.go(.liked) }
                    tile("Downloads", Art(url: nil, size: 52, corner: 8, icon: "arrow.down.circle.fill", tint: MacTheme.downloads)) { nav.go(.downloads) }
                    ForEach(lib.playlists.prefix(6)) { p in tile(p.name, Art(url: lib.cover(of: p), size: 52, corner: 8)) { nav.go(.playlist(p.id)) } }
                }
                let recent = lib.tracks(lib.recent)
                if recent.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Welcome to Tunio").font(.title3.weight(.semibold))
                        Text("Search at the top, or paste a YouTube, Spotify, SoundCloud or TikTok link (songs, playlists and albums). Right-click a song to download it.")
                            .foregroundStyle(MacTheme.muted)
                        Button("Start searching") { nav.focusSearch = true }.buttonStyle(.borderedProminent).padding(.top, 4)
                    }
                    .padding(20).frame(maxWidth: .infinity, alignment: .leading)
                    .glass(RoundedRectangle(cornerRadius: 16, style: .continuous))
                } else {
                    Text("Recently played").font(.title2.weight(.bold))
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 16)], alignment: .leading, spacing: 18) {
                        ForEach(Array(recent.prefix(18).enumerated()), id: \.element.id) { i, t in
                            CoverCard(track: t) { Player.shared.play(recent, at: i, context: "recent") }
                        }
                    }
                }
            }
            .padding(24)
        }
    }

    private func tile<A: View>(_ title: String, _ art: A, action: @escaping () -> Void) -> some View {
        Tile(title: title, art: art, action: action)
    }
}

private struct Tile<A: View>: View {
    let title: String
    let art: A
    let action: () -> Void
    @State private var hover = false
    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                art
                Text(title).font(.headline).lineLimit(2).foregroundStyle(MacTheme.text)
                Spacer(minLength: 0)
            }
            .padding(6)
            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(hover ? MacTheme.selected : MacTheme.hover))
        }
        .buttonStyle(PressStyle())
        .onHover { hover = $0 }
    }
}

private struct CoverCard: View {
    let track: Track
    let play: () -> Void
    @State private var hover = false
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ZStack(alignment: .bottomTrailing) {
                GeometryReader { g in Art(url: track.thumbnail, size: g.size.width, corner: 10) }.aspectRatio(1, contentMode: .fit)
                Image(systemName: "play.fill").font(.system(size: 16, weight: .bold)).foregroundStyle(.black)
                    .frame(width: 42, height: 42).background(Circle().fill(MacTheme.accent))
                    .padding(8).opacity(hover ? 1 : 0).offset(y: hover ? 0 : 6)
            }
            Text(track.title).font(.callout.weight(.semibold)).lineLimit(1)
            Text(track.artist).font(.caption).foregroundStyle(MacTheme.muted).lineLimit(1)
        }
        .padding(8)
        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(hover ? MacTheme.hover : .clear))
        .contentShape(Rectangle())
        .onHover { h in withAnimation(.easeOut(duration: 0.15)) { hover = h } }
        .onTapGesture { play() }
        .contextMenu { TrackMenu(track: track) }
    }
}

struct SearchPage: View {
    @EnvironmentObject private var nav: Nav
    @State private var source: Engine.SearchSource = .youtube
    @State private var results: [Track] = []
    @State private var listTitle: String?
    @State private var linkList: TrackListInfo?
    @State private var loading = false
    @State private var error: String?

    struct TrackListInfo { var title: String; var cover: String?; var sourceUrl: String?; var tracks: [Track] }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    PageTitle(text: listTitle ?? (nav.query.isEmpty ? "Search" : "Results"))
                    Spacer()
                    if !Engine.isLink(nav.query) {
                        Picker("", selection: $source) { ForEach(Engine.SearchSource.allCases) { Text($0.rawValue).tag($0) } }
                            .pickerStyle(.segmented).frame(width: 220)
                    }
                }
                if let l = linkList, l.tracks.count > 1 {
                    HStack(spacing: 10) {
                        Button { Player.shared.play(l.tracks, context: "search") } label: { Label("Play all", systemImage: "play.fill") }
                            .buttonStyle(.borderedProminent)
                        Button {
                            let p = Library.shared.createPlaylist(l.title, tracks: l.tracks, sourceUrl: l.sourceUrl, cover: l.cover)
                            nav.go(.playlist(p.id))
                        } label: { Label("Save as playlist", systemImage: "plus") }
                        Text("\(l.tracks.count) songs").foregroundStyle(MacTheme.muted)
                    }
                }
                if loading {
                    VStack(spacing: 6) { ForEach(0..<8, id: \.self) { i in SkeletonTrackRow(seed: i, cover: 40) } }
                } else if let error {
                    Text(error).foregroundStyle(MacTheme.muted)
                } else if results.isEmpty {
                    Text(nav.query.isEmpty ? "Type a song, an artist, or paste a link at the top." : "No results.").foregroundStyle(MacTheme.muted)
                } else {
                    SongList(tracks: results, context: "search")
                }
            }
            .padding(24)
        }
        .task(id: "\(nav.query)|\(source.rawValue)") { await run() }
    }

    private func run() async {
        let q = nav.query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { results = []; listTitle = nil; linkList = nil; return }
        try? await Task.sleep(nanoseconds: 350_000_000) // wait until you stop typing
        guard !Task.isCancelled else { return }
        loading = true; error = nil
        defer { loading = false }
        do {
            if Engine.isLink(q) {
                let r = try await Engine.resolve(q)
                results = r.tracks
                listTitle = r.title
                linkList = TrackListInfo(title: r.title ?? "Imported", cover: r.cover, sourceUrl: r.sourceUrl ?? q, tracks: r.tracks)
            } else {
                results = try await Engine.search(q, in: source)
                listTitle = nil; linkList = nil
            }
        } catch {
            if !Task.isCancelled { self.error = "Couldn't search: \(error.localizedDescription)" }
        }
    }
}

struct CollectionPage: View {
    let page: Nav.Page
    @EnvironmentObject private var nav: Nav
    @ObservedObject private var lib = Library.shared
    @ObservedObject private var downloads = Downloads.shared

    private var info: (title: String, tracks: [Track], art: AnyView, pid: String?) {
        switch page {
        case .liked: return ("Liked songs", lib.tracks(lib.liked), AnyView(Art(url: nil, size: 150, corner: 12, icon: "heart.fill", tint: MacTheme.liked)), nil)
        case .downloads:
            let t = lib.tracks.values.filter { downloads.isOffline($0) }.sorted { $0.title.lowercased() < $1.title.lowercased() }
            return ("Downloads", t, AnyView(Art(url: nil, size: 150, corner: 12, icon: "arrow.down.circle.fill", tint: MacTheme.downloads)), nil)
        case .recent: return ("Recently played", lib.tracks(lib.recent), AnyView(Art(url: nil, size: 150, corner: 12, icon: "clock.fill", tint: MacTheme.recent)), nil)
        case .playlist(let id):
            guard let p = lib.playlist(id) else { return ("Playlist", [], AnyView(Art(url: nil, size: 150, corner: 12)), nil) }
            return (p.name, lib.tracks(p.trackIds), AnyView(Art(url: lib.cover(of: p), size: 150, corner: 12)), p.id)
        default: return ("", [], AnyView(EmptyView()), nil)
        }
    }

    var body: some View {
        let i = info
        let total = i.tracks.reduce(0) { $0 + $1.durationSec }
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                HStack(alignment: .bottom, spacing: 20) {
                    i.art.shadow(color: .black.opacity(0.4), radius: 18, y: 8)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(i.pid != nil ? "Playlist" : "Collection").font(.caption.weight(.semibold)).foregroundStyle(MacTheme.muted)
                        Text(i.title).font(.system(size: 34, weight: .heavy)).lineLimit(2)
                        Text("\(i.tracks.count) songs" + (total > 0 ? " · \(total / 60) min" : "")).foregroundStyle(MacTheme.muted)
                    }
                }
                HStack(spacing: 12) {
                    Button { Player.shared.play(i.tracks, context: i.pid ?? "\(page)") } label: {
                        Image(systemName: "play.fill").font(.system(size: 20, weight: .bold)).foregroundStyle(.black)
                            .frame(width: 52, height: 52).background(Circle().fill(MacTheme.accent))
                    }
                    .buttonStyle(PressStyle()).disabled(i.tracks.isEmpty)
                    GlassIcon(symbol: "shuffle", size: 38, help: "Shuffle") { Player.shared.play(i.tracks, shuffled: true, context: i.pid ?? "\(page)") }
                    if page != .downloads {
                        let missing = i.tracks.filter { !downloads.isOffline($0) }
                        GlassIcon(symbol: missing.isEmpty ? "checkmark.circle.fill" : "arrow.down.circle", size: 38, active: missing.isEmpty,
                                  help: missing.isEmpty ? "Downloaded" : "Download \(missing.count) songs") { downloads.download(missing) }
                    }
                }
                if i.tracks.isEmpty {
                    Text(page == .liked ? "Songs you like show up here: click ♡ on any song."
                         : page == .downloads ? "Right-click a song › Download to keep it on this Mac."
                         : "Empty for now. Right-click a song › Add to playlist.")
                        .foregroundStyle(MacTheme.muted)
                } else {
                    SongList(tracks: i.tracks, context: i.pid ?? "\(page)", playlistId: i.pid)
                }
            }
            .padding(24)
        }
    }
}
