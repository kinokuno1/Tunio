import SwiftUI

// "Phantom" layouts: grey shapes in the layout of what's coming, with a light sweeping across them, instead of a spinner.

/// The light sweeping across a placeholder (kept inside its rounded shape). Every placeholder on screen sweeps in step.
struct Shimmer: ViewModifier {
    var corner: CGFloat = 0
    func body(content: Content) -> some View {
        content.overlay {
            TimelineView(.animation) { ctx in
                let t = ctx.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1.5) / 1.5
                GeometryReader { g in
                    LinearGradient(colors: [.clear, .white.opacity(0.16), .clear], startPoint: .leading, endPoint: .trailing)
                        .frame(width: max(g.size.width * 0.6, 80))
                        .offset(x: (CGFloat(t) * 2.2 - 1.1) * max(g.size.width, 120))
                }
            }
            .allowsHitTesting(false)
        }
        .clipShape(RoundedRectangle(cornerRadius: corner, style: .continuous))
    }
}

extension View {
    func shimmer(corner: CGFloat = 0) -> some View { modifier(Shimmer(corner: corner)) }
}

/// One grey shape.
struct SkeletonBar: View {
    var width: CGFloat? = nil
    var height: CGFloat = 12
    var corner: CGFloat = 6
    var body: some View {
        RoundedRectangle(cornerRadius: corner, style: .continuous).fill(Color.white.opacity(0.08))
            .frame(width: width, height: height).shimmer(corner: corner)
    }
}

/// The shape of a song row: cover, title, artist.
struct SkeletonTrackRow: View {
    var seed = 0
    var cover: CGFloat = 48
    private static let titles: [CGFloat] = [170, 120, 205, 145, 185, 110, 160]
    private static let subs: [CGFloat] = [90, 120, 70, 105, 80, 115, 95]
    var body: some View {
        HStack(spacing: 12) {
            SkeletonBar(width: cover, height: cover, corner: 6)
            VStack(alignment: .leading, spacing: 8) {
                SkeletonBar(width: Self.titles[seed % 7], height: 13)
                SkeletonBar(width: Self.subs[seed % 7], height: 10)
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
        .opacity(1 - Double(seed) * 0.08) // fades out further down
    }
}

/// The shape of lyrics: lines of different lengths.
struct LyricsSkeleton: View {
    var lineHeight: CGFloat = 22
    private let widths: [CGFloat] = [0.82, 0.62, 0.9, 0.55, 0.76, 0.6, 0.86, 0.48]
    var body: some View {
        GeometryReader { g in
            VStack(alignment: .leading, spacing: lineHeight * 0.85) {
                ForEach(widths.indices, id: \.self) { i in
                    SkeletonBar(width: g.size.width * widths[i], height: lineHeight, corner: lineHeight / 3)
                        .opacity(i == 0 ? 1 : 0.9 - Double(i) * 0.08)
                }
            }
            .padding(.top, 24)
        }
    }
}

/// Three dots bouncing in turn: for short waits, instead of a spinner.
struct LoadingDots: View {
    var size: CGFloat = 7
    var color: Color = .white
    var body: some View {
        TimelineView(.animation) { ctx in
            let t = ctx.date.timeIntervalSinceReferenceDate
            HStack(spacing: size * 0.7) {
                ForEach(0..<3) { i in
                    let s = sin((t * 6) - Double(i) * 0.9)
                    Circle().fill(color).frame(width: size, height: size)
                        .offset(y: CGFloat(-max(0, s)) * size * 0.9)
                        .opacity(0.45 + 0.55 * max(0, s))
                }
            }
            .frame(height: size * 2.2)
        }
    }
}

/// Light messages that change every few seconds while a song gets ready.
enum WaitingLines {
    static let song = ["Finding the song…", "Tuning the strings…", "Warming up the speakers…", "Dusting off the vinyl…", "Almost there…"]
    static func pick(_ list: [String], _ date: Date, every: Double = 2.6) -> String {
        list[Int(date.timeIntervalSinceReferenceDate / every) % list.count]
    }
}
