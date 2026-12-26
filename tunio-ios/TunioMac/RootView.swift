import AppKit
import SwiftUI

struct RootView: View {
    @EnvironmentObject private var nav: Nav
    @ObservedObject private var player = Player.shared
    @AppStorage("mac.coverTint") private var coverTint = true

    var body: some View {
        ZStack {
            MacTheme.bg.ignoresSafeArea()
            if coverTint { Ambient(url: player.current?.thumbnail).ignoresSafeArea() }
            VStack(spacing: 0) {
                TopBar()
                HStack(alignment: .top, spacing: 10) {
                    Sidebar().frame(width: 230)
                    Page()
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(MacTheme.panel))
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    if let p = nav.panel {
                        SidePanel(panel: p).frame(width: 300).transition(.move(edge: .trailing).combined(with: .opacity))
                    }
                }
                .padding(.horizontal, 10)
                .animation(.spring(response: 0.35, dampingFraction: 0.85), value: nav.panel)
                ActivityStrip().padding(.horizontal, 10).padding(.top, 8)
                PlayerBar().padding(10)
            }
        }
        .ignoresSafeArea(.container, edges: .top)
        .focusable()
        .focusEffectDisabled()
        .onKeyPress(.space) {
            // Space plays / pauses, except while typing.
            if NSApp.keyWindow?.firstResponder is NSText { return .ignored }
            player.toggle()
            return .handled
        }
    }
}

/// The song's cover, blurred and dimmed, behind everything: the colour Liquid Glass picks up.
private struct Ambient: View {
    let url: String?
    var body: some View {
        GeometryReader { geo in
            if let u = url, let link = URL(string: u) {
                AsyncImage(url: link) { phase in
                    if let img = phase.image {
                        img.resizable().scaledToFill()
                            .frame(width: geo.size.width, height: geo.size.height)
                            .blur(radius: 90).saturation(1.4).opacity(0.45)
                            .overlay(MacTheme.bg.opacity(0.35))
                    }
                }
                .id(u)
                .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.8), value: url)
        .allowsHitTesting(false)
    }
}

/// Tunio's own top bar, in the title bar area next to the traffic lights. Drag it to move the window,
/// double-click it to zoom, like a normal Mac title bar.
private struct TopBar: View {
    @EnvironmentObject private var nav: Nav
    @FocusState private var searching: Bool

    var body: some View {
        HStack(spacing: 8) {
            Color.clear.frame(width: 66) // room for the red / yellow / green buttons
            GlassIcon(symbol: "chevron.left", size: 30, help: "Back") { nav.back() }.disabled(!nav.canGoBack).opacity(nav.canGoBack ? 1 : 0.4)
            GlassIcon(symbol: "chevron.right", size: 30, help: "Forward") { nav.forward() }.disabled(!nav.canGoForward).opacity(nav.canGoForward ? 1 : 0.4)
            Spacer(minLength: 12)
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass").foregroundStyle(MacTheme.muted)
                TextField("Search, or paste a YouTube, Spotify, SoundCloud or TikTok link", text: $nav.query)
                    .textFieldStyle(.plain)
                    .focused($searching)
                    .onSubmit { nav.go(.search) }
                if !nav.query.isEmpty {
                    Button { nav.query = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(MacTheme.faint) }
                        .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 14)
            .frame(maxWidth: 460, minHeight: 34)
            .glass(Capsule(), interactive: true)
            .onChange(of: searching) { _, now in if now { nav.go(.search) } }
            .onChange(of: nav.focusSearch) { _, now in if now { searching = true; nav.focusSearch = false } }
            Spacer(minLength: 12)
            GlassIcon(symbol: "house.fill", size: 30, active: nav.page == .home, help: "Home") { nav.go(.home) }
            GlassIcon(symbol: "gearshape.fill", size: 30, active: nav.page == .settings, help: "Settings") { nav.go(.settings) }
        }
        .padding(.horizontal, 12)
        .frame(height: 52)
        .background(DragArea())
        .glassGroup()
    }
}

/// Empty parts of the top bar move the window (and double-click zooms it).
private struct DragArea: NSViewRepresentable {
    final class V: NSView {
        override var mouseDownCanMoveWindow: Bool { true }
        override func mouseDown(with event: NSEvent) {
            if event.clickCount == 2 { window?.zoom(nil) } else { window?.performDrag(with: event) }
        }
    }
    func makeNSView(context: Context) -> NSView { V() }
    func updateNSView(_ nsView: NSView, context: Context) {}
}

private struct Page: View {
    @EnvironmentObject private var nav: Nav
    var body: some View {
        Group {
            switch nav.page {
            case .home: HomePage()
            case .search: SearchPage()
            case .liked, .downloads, .recent, .playlist: CollectionPage(page: nav.page)
            case .settings: SettingsPage()
            }
        }
        .id(nav.page)
        .transition(.opacity)
    }
}

/// Your Library, in a glass panel.
private struct Sidebar: View {
    @EnvironmentObject private var nav: Nav
    @ObservedObject private var lib = Library.shared
    @ObservedObject private var downloads = Downloads.shared
    @State private var naming = false
    @State private var newName = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 2) {
                item(.home, "Home", "house.fill")
                item(.search, "Search", "magnifyingglass")
                Text("Your Library").font(.caption.weight(.semibold)).foregroundStyle(MacTheme.faint)
                    .padding(.horizontal, 10).padding(.top, 14).padding(.bottom, 4)
                item(.liked, "Liked songs", "heart.fill", tint: MacTheme.liked, sub: "\(lib.liked.count) songs")
                item(.downloads, "Downloads", "arrow.down.circle.fill", tint: MacTheme.downloads, sub: "\(downloads.offline.count) songs")
                item(.recent, "Recently played", "clock.fill", tint: MacTheme.recent, sub: "\(lib.recent.count) songs")
                HStack {
                    Text("Playlists").font(.caption.weight(.semibold)).foregroundStyle(MacTheme.faint)
                    Spacer()
                    Button { newName = ""; naming = true } label: { Image(systemName: "plus") }
                        .buttonStyle(.plain).foregroundStyle(MacTheme.muted).help("New playlist")
                }
                .padding(.horizontal, 10).padding(.top, 14).padding(.bottom, 4)
                ForEach(lib.playlists) { p in
                    row(.playlist(p.id), p.name, sub: "\(p.trackIds.count) songs") { Art(url: lib.cover(of: p), size: 34, corner: 6) }
                        .contextMenu {
                            Button("Play") { Player.shared.play(lib.tracks(p.trackIds), context: p.id) }
                            Button("Download all") { Downloads.shared.download(lib.tracks(p.trackIds)) }
                            Divider()
                            Button("Delete playlist", role: .destructive) { lib.deletePlaylist(p.id); if nav.page == .playlist(p.id) { nav.go(.home) } }
                        }
                }
            }
            .padding(8)
        }
        .scrollIndicators(.never)
        .frame(maxHeight: .infinity)
        .glass(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .alert("New playlist", isPresented: $naming) {
            TextField("Name", text: $newName)
            Button("Create") { let p = lib.createPlaylist(newName.isEmpty ? "My playlist" : newName); nav.go(.playlist(p.id)) }
            Button("Cancel", role: .cancel) {}
        }
    }

    private func item(_ page: Nav.Page, _ title: String, _ symbol: String, tint: Color? = nil, sub: String? = nil) -> some View {
        row(page, title, sub: sub) {
            if let tint {
                Art(url: nil, size: 34, corner: 6, icon: symbol, tint: tint)
            } else {
                Image(systemName: symbol).frame(width: 34, height: 26).foregroundStyle(nav.page == page ? MacTheme.text : MacTheme.muted)
            }
        }
    }

    private func row<L: View>(_ page: Nav.Page, _ title: String, sub: String?, @ViewBuilder leading: () -> L) -> some View {
        SidebarRow(selected: nav.page == page, title: title, sub: sub, leading: leading()) { nav.go(page) }
    }
}

private struct SidebarRow<L: View>: View {
    let selected: Bool
    let title: String
    let sub: String?
    let leading: L
    let action: () -> Void
    @State private var hover = false

    var body: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                leading
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).lineLimit(1).foregroundStyle(MacTheme.text)
                    if let sub { Text(sub).font(.caption).foregroundStyle(MacTheme.faint).lineLimit(1) }
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 8).padding(.vertical, 5)
            .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(selected ? MacTheme.selected : hover ? MacTheme.hover : .clear))
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .onHover { hover = $0 }
    }
}
