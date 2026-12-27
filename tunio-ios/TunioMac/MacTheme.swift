import SwiftUI

/// Tunio's Mac theme: neutral graphite (not purple), the Mac's own accent colour for what you act on, and the
/// song's cover softly tinting the background behind Liquid Glass panels. 60 % graphite, 30 % glass, 10 % accent.
enum MacTheme {
    static let bg = Color(red: 0x0F / 255, green: 0x10 / 255, blue: 0x12 / 255)
    static let panel = Color.white.opacity(0.045)
    static let hover = Color.white.opacity(0.07)
    static let selected = Color.white.opacity(0.12)
    static let text = Color.white.opacity(0.95)
    static let muted = Color.white.opacity(0.58)
    static let faint = Color.white.opacity(0.36)
    static let line = Color.white.opacity(0.08)
    static var accent: Color { .accentColor } // follows System Settings › Appearance › Accent colour
    static let liked = Color(red: 0.93, green: 0.30, blue: 0.40)
    static let downloads = Color(red: 0.20, green: 0.70, blue: 0.55)
    static let recent = Color(red: 0.95, green: 0.62, blue: 0.25)
}

extension View {
    /// Liquid Glass on macOS 26, a frosted material before.
    @ViewBuilder
    func glass<S: Shape>(_ shape: S, interactive: Bool = false) -> some View {
        #if compiler(>=6.2)
        if #available(macOS 26.0, *) {
            self.glassEffect(interactive ? .regular.interactive() : .regular, in: shape)
        } else {
            self.background(.ultraThinMaterial, in: shape).overlay(shape.stroke(MacTheme.line))
        }
        #else
        self.background(.ultraThinMaterial, in: shape).overlay(shape.stroke(MacTheme.line))
        #endif
    }

    /// Groups glass shapes so they blend into each other on macOS 26.
    @ViewBuilder
    func glassGroup() -> some View {
        #if compiler(>=6.2)
        if #available(macOS 26.0, *) { GlassEffectContainer { self } } else { self }
        #else
        self
        #endif
    }
}

/// A round glass button (top bar, player).
struct GlassIcon: View {
    let symbol: String
    var size: CGFloat = 32
    var active = false
    var help = ""
    let action: () -> Void
    @State private var hover = false

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: size * 0.42, weight: .semibold))
                .foregroundStyle(active ? MacTheme.accent : (hover ? MacTheme.text : MacTheme.muted))
                .frame(width: size, height: size)
                .contentShape(Circle())
        }
        .buttonStyle(PressStyle())
        .glass(Circle(), interactive: true)
        .onHover { hover = $0 }
        .help(help)
    }
}

/// Small press animation for everything clickable.
struct PressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.92 : 1)
            .animation(.spring(response: 0.25, dampingFraction: 0.6), value: configuration.isPressed)
    }
}

/// A song's cover (or a coloured tile with an icon).
struct Art: View {
    let url: String?
    var size: CGFloat
    var corner: CGFloat = 6
    var icon = "music.note"
    var tint: Color = MacTheme.panel

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: corner, style: .continuous).fill(tint)
            if let saved = CoverStore.image(url) {
                Image(platform: saved).resizable().scaledToFill()
            } else if let u = url, let link = URL(string: u) {
                AsyncImage(url: link) { phase in
                    if let img = phase.image { img.resizable().scaledToFill() }
                    else if phase.error != nil { placeholder }
                    else { Color.white.opacity(0.05).shimmer() }
                }
            } else {
                placeholder
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: corner, style: .continuous))
    }

    private var placeholder: some View {
        Image(systemName: icon).font(.system(size: size * 0.38, weight: .medium)).foregroundStyle(.white.opacity(0.85))
    }
}

func clock(_ s: Double) -> String {
    guard s.isFinite, s >= 0 else { return "0:00" }
    let t = Int(s)
    return t >= 3600 ? String(format: "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60) : String(format: "%d:%02d", t / 60, t % 60)
}
