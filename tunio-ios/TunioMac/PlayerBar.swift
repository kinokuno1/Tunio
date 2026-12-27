import SwiftUI

/// The player, floating at the bottom in Liquid Glass.
struct PlayerBar: View {
    @EnvironmentObject private var nav: Nav
    @ObservedObject private var player = Player.shared
    @ObservedObject private var time = Clock.shared
    @ObservedObject private var lib = Library.shared
    @State private var scrub: Double?
    @AppStorage("mac.volume") private var volume = 0.8

    var body: some View {
        HStack(spacing: 16) {
            // what's playing
            HStack(spacing: 12) {
                Art(url: player.current?.thumbnail, size: 52, corner: 8)
                    .shadow(color: .black.opacity(0.35), radius: 8, y: 4)
                VStack(alignment: .leading, spacing: 2) {
                    Text(player.current?.title ?? "Nothing playing").font(.headline).lineLimit(1)
                    Text(player.current?.artist ?? "Pick a song to start").font(.callout).foregroundStyle(MacTheme.muted).lineLimit(1)
                }
                if let t = player.current {
                    Button { lib.toggleLike(t) } label: {
                        Image(systemName: lib.isLiked(t) ? "heart.fill" : "heart").foregroundStyle(lib.isLiked(t) ? MacTheme.liked : MacTheme.muted)
                    }
                    .buttonStyle(PressStyle())
                }
            }
            .frame(minWidth: 220, maxWidth: 320, alignment: .leading)

            // controls + progress
            VStack(spacing: 6) {
                HStack(spacing: 18) {
                    small(player.smart ? "sparkles" : "shuffle", on: player.shuffle || player.smart, help: "Shuffle") { player.toggleShuffle() }
                    small("backward.fill", help: "Previous") { player.previous() }
                    Button { player.toggle() } label: {
                        ZStack {
                            Circle().fill(Color.white)
                            if player.isLoading {
                                Image(systemName: "play.fill").foregroundStyle(Color(white: 0.08)).symbolEffect(.pulse)
                            } else {
                                Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                                    .font(.system(size: 16, weight: .bold))
                                    .foregroundStyle(Color(white: 0.08))
                                    .offset(x: player.isPlaying ? 0 : 1.5) // a play triangle looks centred a bit to the right
                            }
                        }
                        .frame(width: 38, height: 38)
                        // Drawn as one flat layer: inside Liquid Glass, macOS otherwise restyles the symbol's colour
                        // to match the glass, and it vanished into the white circle.
                        .compositingGroup()
                        .environment(\.colorScheme, .light)
                    }
                    .buttonStyle(PressStyle()).disabled(player.current == nil)
                    small("forward.fill", help: "Next") { player.next() }
                    small(player.repeatMode == .one ? "repeat.1" : "repeat", on: player.repeatMode != .off, help: "Repeat") { player.cycleRepeat() }
                }
                HStack(spacing: 8) {
                    Text(clock(scrub ?? time.time)).font(.caption).monospacedDigit().foregroundStyle(MacTheme.faint).frame(width: 40, alignment: .trailing)
                    Slider(value: Binding(get: { scrub ?? time.time }, set: { scrub = $0 }), in: 0...max(time.duration, 1)) { editing in
                        if !editing, let s = scrub { player.seek(to: s); scrub = nil }
                    }
                    .controlSize(.mini)
                    Text(clock(time.duration)).font(.caption).monospacedDigit().foregroundStyle(MacTheme.faint).frame(width: 40, alignment: .leading)
                }
            }
            .frame(maxWidth: 560)

            // extras
            HStack(spacing: 12) {
                small("quote.bubble", on: nav.panel == .lyrics, help: "Lyrics (⌘L)") { nav.panel = nav.panel == .lyrics ? nil : .lyrics }
                small("list.bullet", on: nav.panel == .queue, help: "Queue (⌘U)") { nav.panel = nav.panel == .queue ? nil : .queue }
                Image(systemName: volume == 0 ? "speaker.slash.fill" : volume < 0.5 ? "speaker.wave.1.fill" : "speaker.wave.2.fill")
                    .foregroundStyle(MacTheme.muted).frame(width: 18)
                Slider(value: $volume, in: 0...1).controlSize(.mini).frame(width: 90)
            }
            .frame(minWidth: 200, maxWidth: 320, alignment: .trailing)
        }
        .padding(.horizontal, 14).padding(.vertical, 10)
        .glass(RoundedRectangle(cornerRadius: 22, style: .continuous))
        .onAppear { player.volume = Float(volume) }
        .onChange(of: volume) { _, v in player.volume = Float(v) }
    }

    private func small(_ symbol: String, on: Bool = false, help: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 14, weight: .semibold))
                .foregroundStyle(on ? MacTheme.accent : MacTheme.muted)
                .frame(width: 26, height: 26).contentShape(Rectangle())
        }
        .buttonStyle(PressStyle()).help(help)
    }
}

/// Lyrics or the queue, in a glass panel on the right.
struct SidePanel: View {
    let panel: Nav.Panel
    @EnvironmentObject private var nav: Nav

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(panel == .lyrics ? "Lyrics" : "Queue").font(.headline)
                Spacer()
                Button { nav.panel = nil } label: { Image(systemName: "xmark") }.buttonStyle(.plain).foregroundStyle(MacTheme.muted)
            }
            .padding(14)
            if panel == .lyrics { LyricsPanel() } else { QueuePanel() }
        }
        .frame(maxHeight: .infinity)
        .glass(RoundedRectangle(cornerRadius: 16, style: .continuous))
    }
}

private struct LyricsPanel: View {
    @ObservedObject private var player = Player.shared
    @ObservedObject private var time = Clock.shared
    @State private var result: LyricsResult?
    @State private var loading = false

    private var activeIndex: Int? {
        guard let lines = result?.synced else { return nil }
        return lines.lastIndex { $0.time <= time.time + 0.25 }
    }

    var body: some View {
        Group {
            if player.current == nil {
                note("Play a song to see its lyrics.")
            } else if loading {
                LyricsSkeleton(lineHeight: 18).padding(.horizontal, 4)
            } else if let lines = result?.synced, !lines.isEmpty {
                ScrollViewReader { proxy in
                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            ForEach(Array(lines.enumerated()), id: \.offset) { i, l in
                                Text(l.text.isEmpty ? "♪" : l.text)
                                    .font(.system(size: 19, weight: .bold))
                                    .foregroundStyle(i == activeIndex ? MacTheme.text : MacTheme.faint)
                                    .scaleEffect(i == activeIndex ? 1.02 : 1, anchor: .leading)
                                    .animation(.easeOut(duration: 0.25), value: activeIndex)
                                    .id(i)
                                    .onTapGesture { player.seek(to: l.time) }
                            }
                        }
                        .padding(.horizontal, 16).padding(.vertical, 60)
                    }
                    .onChange(of: activeIndex) { _, i in if let i { withAnimation(.easeInOut(duration: 0.45)) { proxy.scrollTo(i, anchor: .center) } } }
                }
                .mask(LinearGradient(colors: [.clear, .black, .black, .clear], startPoint: .top, endPoint: .bottom))
            } else if let plain = result?.plain {
                ScrollView { Text(plain).font(.system(size: 15, weight: .medium)).foregroundStyle(MacTheme.muted).padding(16) }
            } else if result?.instrumental == true {
                note("Instrumental: no lyrics.")
            } else {
                note("No lyrics found for this song.")
            }
        }
        .task(id: player.current?.id) {
            guard let t = player.current else { result = nil; return }
            loading = true
            result = await Lyrics.get(t)
            loading = false
        }
    }

    private func note(_ s: String) -> some View {
        Text(s).foregroundStyle(MacTheme.muted).frame(maxWidth: .infinity, maxHeight: .infinity).padding()
    }
}

private struct QueuePanel: View {
    @ObservedObject private var player = Player.shared

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 4) {
                if let t = player.current {
                    Text("Now playing").font(.caption.weight(.semibold)).foregroundStyle(MacTheme.faint).padding(.horizontal, 14)
                    row(t, recommended: false) {}
                }
                Text(player.upNext.isEmpty ? "Nothing up next" : "Next up").font(.caption.weight(.semibold)).foregroundStyle(MacTheme.faint)
                    .padding(.horizontal, 14).padding(.top, 10)
                ForEach(Array(player.upNext.enumerated()), id: \.offset) { i, t in
                    row(t, recommended: player.recommended.contains(t.id)) { player.jump(to: player.index + 1 + i) }
                        .contextMenu { Button("Remove from queue") { player.removeFromQueue(at: player.index + 1 + i) } }
                }
            }
            .padding(.bottom, 12)
        }
    }

    private func row(_ t: Track, recommended: Bool, tap: @escaping () -> Void) -> some View {
        HStack(spacing: 10) {
            Art(url: t.thumbnail, size: 36, corner: 5)
            VStack(alignment: .leading, spacing: 1) {
                Text(t.title).lineLimit(1)
                HStack(spacing: 4) {
                    if recommended { Text("Recommended").font(.caption2.weight(.semibold)).foregroundStyle(MacTheme.accent) }
                    Text(t.artist).font(.caption).foregroundStyle(MacTheme.muted).lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14).padding(.vertical, 4)
        .contentShape(Rectangle())
        .onTapGesture(count: 2, perform: tap)
    }
}

/// Above the player: "Deleted “X” · Undo" with a shrinking timer bar, and songs / videos on their way with Cancel.
struct ActivityStrip: View {
    @ObservedObject private var undo = Undo.shared
    @ObservedObject private var downloads = Downloads.shared
    @ObservedObject private var video = VideoMode.shared

    var body: some View {
        VStack(spacing: 6) {
            if let p = undo.pending {
                HStack(spacing: 12) {
                    Image(systemName: "trash").foregroundStyle(MacTheme.muted)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(p.message).lineLimit(1)
                        TimelineView(.animation) { ctx in
                            let left = max(0, 1 - ctx.date.timeIntervalSince(p.started) / Undo.seconds)
                            GeometryReader { g in
                                Capsule().fill(MacTheme.line)
                                    .overlay(alignment: .leading) { Capsule().fill(MacTheme.text).frame(width: g.size.width * left) }
                            }
                            .frame(height: 3)
                        }
                    }
                    Button("Undo") { withAnimation { undo.undo() } }.buttonStyle(.borderedProminent)
                }
                .padding(.horizontal, 14).padding(.vertical, 10)
                .glass(RoundedRectangle(cornerRadius: 14, style: .continuous))
                .id(p.id)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
            if !downloads.progress.isEmpty {
                let done = downloads.progress.values.reduce(0, +) / Double(max(downloads.progress.count, 1))
                row("arrow.down.circle", "Downloading \(downloads.progress.count) song\(downloads.progress.count == 1 ? "" : "s")", done) { downloads.cancelAll() }
            }
            if let v = video.progress {
                row("film", (v.step == .making ? "Making the video of " : "Downloading the video of ") + "“\(v.title)”", v.fraction) { video.cancel() }
            }
        }
        .frame(maxWidth: 560)
        .animation(.spring(response: 0.35, dampingFraction: 0.85), value: undo.pending?.id)
    }

    private func row(_ icon: String, _ text: String, _ fraction: Double?, cancel: @escaping () -> Void) -> some View {
        HStack(spacing: 12) {
            Image(systemName: icon).foregroundStyle(MacTheme.muted)
            VStack(alignment: .leading, spacing: 6) {
                Text(text).lineLimit(1)
                if let f = fraction { ProgressView(value: f).controlSize(.small) } else { ProgressView().progressViewStyle(.linear).controlSize(.small) }
            }
            Button("Cancel", action: cancel)
        }
        .padding(.horizontal, 14).padding(.vertical, 10)
        .glass(RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}
