import SwiftUI

/// Settings: simple things first; the technical ones (home server, video mode) under Advanced.
struct SettingsPage: View {
    var inWindow = false
    @ObservedObject private var home = HomeServer.shared
    @ObservedObject private var video = VideoMode.shared
    @ObservedObject private var downloads = Downloads.shared
    @AppStorage("mac.coverTint") private var coverTint = true
    @State private var address = HomeServer.shared.address
    @State private var password = HomeServer.shared.password
    @State private var advanced = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if !inWindow { Text("Settings").font(.system(size: 30, weight: .bold)) }
                section("Appearance") {
                    Toggle("Tint the window with the song's cover", isOn: $coverTint)
                    Text("Accent colour: Tunio uses your Mac's (System Settings › Appearance).").font(.caption).foregroundStyle(MacTheme.muted)
                }
                section("Storage") {
                    HStack {
                        Text("\(downloads.offline.count) songs downloaded · \(ByteCountFormatter.string(fromByteCount: downloads.totalBytes, countStyle: .file))")
                        Spacer()
                        Button("Remove all", role: .destructive) { downloads.removeAll() }.disabled(downloads.offline.isEmpty)
                    }
                }
                Button { withAnimation(.easeInOut) { advanced.toggle() } } label: {
                    HStack(spacing: 10) {
                        Rectangle().fill(MacTheme.line).frame(height: 1)
                        Text("Advanced settings").font(.callout.weight(.semibold)).foregroundStyle(MacTheme.muted).fixedSize()
                        Image(systemName: "chevron.down").rotationEffect(.degrees(advanced ? 180 : 0)).foregroundStyle(MacTheme.muted)
                        Rectangle().fill(MacTheme.line).frame(height: 1)
                    }
                }
                .buttonStyle(.plain).padding(.top, 10)
                if advanced {
                    section("Home server") {
                        HStack { Text("Status"); Spacer(); Text(status).foregroundStyle(MacTheme.muted) }
                        TextField("Address, like http://192.168.1.20:8484", text: $address).textFieldStyle(.roundedBorder)
                        SecureField("Password", text: $password).textFieldStyle(.roundedBorder)
                        HStack {
                            Button("Find on my network") { home.discover() }
                            Spacer()
                            Button("Connect") {
                                home.configure(address: address, password: password)
                                Task { await home.check(force: true) }
                            }
                            .buttonStyle(.borderedProminent)
                        }
                        Text("A Raspberry Pi that keeps every song you play so it starts instantly, and makes music videos. Paste the address and password the installer showed you.")
                            .font(.caption).foregroundStyle(MacTheme.muted)
                    }
                    section("Video mode") {
                        Toggle("Add “Download video” to songs", isOn: $video.on)
                        if video.on {
                            Picker("Resolution", selection: $video.height) { ForEach(VideoMode.heights, id: \.self) { Text("\($0)p").tag($0) } }
                            Picker("Subtitles", selection: $video.subs) { ForEach(VideoMode.subtitleChoices, id: \.0) { Text($0.1).tag($0.0) } }
                        }
                        Text("Videos are made by your home server.").font(.caption).foregroundStyle(MacTheme.muted)
                    }
                }
                Text("Tunio for Mac").font(.caption).foregroundStyle(MacTheme.faint).frame(maxWidth: .infinity).padding(.top, 8)
            }
            .padding(24)
        }
        .onReceive(home.$address) { address = $0 }
    }

    private var status: String {
        switch home.status {
        case .notSetUp: return "Not set up"
        case .checking: return "Checking…"
        case .online(let n): return "Online · \(n) songs ready"
        case .offline: return "Can't reach it"
        case .wrongPassword: return "Wrong password"
        }
    }

    private func section<C: View>(_ title: String, @ViewBuilder content: () -> C) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.headline)
            content()
        }
        .padding(16)
        .frame(maxWidth: 640, alignment: .leading)
        .glass(RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}
