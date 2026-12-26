import AVKit
import SwiftUI

/// The Videos tab: music videos saved on this iPhone, to watch offline.
struct VideosView: View {
    @ObservedObject private var video = VideoMode.shared
    @State private var playing: VideoMode.Saved?
    @State private var deleting: VideoMode.Saved?

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 18) {
                if video.saved.isEmpty {
                    VStack(spacing: 10) {
                        Image(systemName: "film.stack").font(.system(size: 44)).foregroundStyle(Theme.muted)
                        Text("No videos yet").font(.headline)
                        Text("Tap ⋯ on a song and choose “Download video”. It shows up here, ready to watch without internet.")
                            .font(.subheadline).foregroundStyle(Theme.muted).multilineTextAlignment(.center)
                    }
                    .padding(.top, 80).padding(.horizontal, 32)
                }
                ForEach(video.saved) { v in
                    VStack(alignment: .leading, spacing: 8) {
                        Button { playing = v } label: {
                            ZStack {
                                Rectangle().fill(Theme.c30)
                                if let u = v.thumbnail, let url = URL(string: u) {
                                    AsyncImage(url: url) { $0.image?.resizable().scaledToFill() }
                                }
                                Color.black.opacity(0.18)
                                Image(systemName: "play.fill").font(.title2).foregroundStyle(.black)
                                    .frame(width: 56, height: 56).background(Circle().fill(.white))
                            }
                            .aspectRatio(16 / 9, contentMode: .fit)
                            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        }
                        .buttonStyle(.press)
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(v.title).font(.headline).lineLimit(1)
                                Text([v.artist, ByteCountFormatter.string(fromByteCount: v.bytes, countStyle: .file)].filter { !$0.isEmpty }.joined(separator: " · "))
                                    .font(.caption).foregroundStyle(Theme.muted).lineLimit(1)
                            }
                            Spacer()
                            Button { deleting = v } label: { Image(systemName: "trash").foregroundStyle(Theme.muted).frame(width: 40, height: 40) }
                                .buttonStyle(.press)
                        }
                    }
                    .padding(.horizontal, 16)
                }
            }
            .padding(.bottom, 24)
        }
        .navigationTitle("Videos")
        .onAppear { video.refreshSaved() }
        .fullScreenCover(item: $playing) { v in VideoPlayerScreen(video: v) }
        .confirmationDialog("Delete this video?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), titleVisibility: .visible) {
            Button("Delete", role: .destructive) { if let d = deleting { video.delete(d) }; deleting = nil }
        } message: { Text("“\(deleting?.title ?? "")” will be removed from this iPhone.") }
    }
}

/// Full-screen player for an offline video. The music pauses; it turns sideways with the phone (rotation lock respected).
struct VideoPlayerScreen: View {
    let video: VideoMode.Saved
    @Environment(\.dismiss) private var dismiss
    @State private var player: AVPlayer?

    var body: some View {
        ZStack(alignment: .topLeading) {
            Color.black.ignoresSafeArea()
            if let player { VideoPlayer(player: player).ignoresSafeArea() }
            Button { dismiss() } label: {
                Image(systemName: "xmark").font(.headline).foregroundStyle(.white).frame(width: 40, height: 40)
                    .background(Circle().fill(.black.opacity(0.45)))
            }
            .padding(14)
        }
        .onAppear {
            if Player.shared.isPlaying { Player.shared.toggle() }
            let p = AVPlayer(url: video.url)
            p.play()
            player = p
        }
        .onDisappear { player?.pause(); player = nil }
    }
}

/// Progress for what's on its way: one bar for songs, one for videos. Each shows step 1 (getting it ready / making
/// the video) and starts again from 0 for step 2 (downloading it to this iPhone).
struct TransfersBar: View {
    @ObservedObject private var downloads = Downloads.shared
    @ObservedObject private var video = VideoMode.shared
    @ObservedObject private var lib = Library.shared

    var body: some View {
        VStack(spacing: 6) {
            if let first = downloads.progress.first {
                let id = first.key, p = first.value
                let t = lib.track(id)
                row(icon: "music.note", title: t?.title ?? "Song",
                    label: p <= 0 ? "Getting the song ready" + more : "Downloading \(Int(p * 100))%" + more,
                    fraction: p <= 0 ? nil : p, key: "song-\(id)-\(p <= 0)")
            }
            if let v = video.progress {
                row(icon: "film", title: v.title,
                    label: (v.step == .making ? "Making the video" : "Downloading the video")
                        + (v.fraction.map { " \(Int($0 * 100))%" } ?? "…") + (video.waiting > 1 ? "  ·  \(video.waiting - 1) more" : ""),
                    fraction: v.fraction, key: "video-\(v.title)-\(v.step)")
            }
        }
        .animation(.spring(response: 0.35, dampingFraction: 0.85), value: downloads.progress.count)
        .animation(.spring(response: 0.35, dampingFraction: 0.85), value: video.progress?.step)
    }

    private var more: String { downloads.progress.count > 1 ? "  ·  \(downloads.progress.count - 1) more" : "" }

    private func row(icon: String, title: String, label: String, fraction: Double?, key: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 10) {
                Image(systemName: icon).font(.subheadline)
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).font(.footnote.weight(.semibold)).lineLimit(1)
                    Text(label).font(.caption2).foregroundStyle(Theme.muted).lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            if let f = fraction {
                ProgressView(value: f).tint(Theme.text).id(key) // a new step = a fresh bar from 0
            } else {
                SlidingBar().id(key)
            }
        }
        .padding(.horizontal, 12).padding(.vertical, 9)
        .glassy(cornerRadius: 14)
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}

/// A bar for a step that has no percentage yet: a short piece slides back and forth.
private struct SlidingBar: View {
    @State private var x: CGFloat = -0.3
    var body: some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(Theme.text.opacity(0.15))
                Capsule().fill(Theme.text).frame(width: g.size.width * 0.3).offset(x: g.size.width * x)
            }
            .clipShape(Capsule())
        }
        .frame(height: 4)
        .onAppear { withAnimation(.easeInOut(duration: 0.9).repeatForever(autoreverses: true)) { x = 1.0 } }
    }
}
