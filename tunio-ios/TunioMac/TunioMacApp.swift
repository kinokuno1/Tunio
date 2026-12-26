import AppKit
import SwiftUI

/// Tunio for Mac: a native SwiftUI app (no web view) that shares the iPhone app's engine, player and library.
@main
struct TunioMacApp: App {
    @StateObject private var nav = Nav()
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    var body: some Scene {
        WindowGroup("Tunio") {
            RootView()
                .environmentObject(nav)
                .frame(minWidth: 860, minHeight: 560)
                .preferredColorScheme(.dark)
                .task {
                    await HomeServer.shared.check(force: true)
                    Library.shared.fillArtwork()
                }
        }
        .windowStyle(.hiddenTitleBar)          // Tunio draws its own top bar, next to the traffic lights
        .defaultSize(width: 1080, height: 700) // smaller than full screen when it opens
        .windowResizability(.contentMinSize)
        .commands {
            CommandMenu("Playback") {
                Button(Player.shared.isPlaying ? "Pause" : "Play") { Player.shared.toggle() }
                    .keyboardShortcut(.return, modifiers: .command)
                Button("Next") { Player.shared.next() }.keyboardShortcut(.rightArrow, modifiers: .command)
                Button("Previous") { Player.shared.previous() }.keyboardShortcut(.leftArrow, modifiers: .command)
                Divider()
                Button("Shuffle") { Player.shared.toggleShuffle() }.keyboardShortcut("s", modifiers: [.command, .option])
                Button("Repeat") { Player.shared.cycleRepeat() }.keyboardShortcut("r", modifiers: [.command, .option])
            }
            CommandGroup(after: .sidebar) {
                Button("Search") { nav.focusSearch = true }.keyboardShortcut("f", modifiers: .command)
                Button("Lyrics") { nav.panel = nav.panel == .lyrics ? nil : .lyrics }.keyboardShortcut("l", modifiers: .command)
                Button("Queue") { nav.panel = nav.panel == .queue ? nil : .queue }.keyboardShortcut("u", modifiers: .command)
            }
        }
        Settings { SettingsPage(inWindow: true).frame(width: 520, height: 560).preferredColorScheme(.dark) }
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    /// Closing the window quits Tunio (one window, like Music).
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }

    /// tunio://pair?u=…&k=… links (the home server's QR code page) set up the home server.
    func application(_ application: NSApplication, open urls: [URL]) {
        for url in urls where url.scheme == "tunio" { HomeServer.shared.pair(url) }
    }
}

/// Where you are in the app, with back / forward like a browser.
@MainActor
final class Nav: ObservableObject {
    enum Page: Hashable { case home, search, liked, downloads, recent, playlist(String), settings }
    enum Panel { case lyrics, queue }

    @Published private(set) var stack: [Page] = [.home]
    @Published private(set) var position = 0
    @Published var query = ""
    @Published var focusSearch = false
    @Published var panel: Panel?

    var page: Page { stack[position] }
    var canGoBack: Bool { position > 0 }
    var canGoForward: Bool { position < stack.count - 1 }

    func go(_ p: Page) {
        guard p != page else { return }
        stack = Array(stack[...position]) + [p]
        position = stack.count - 1
    }
    func back() { if canGoBack { position -= 1 } }
    func forward() { if canGoForward { position += 1 } }
}
