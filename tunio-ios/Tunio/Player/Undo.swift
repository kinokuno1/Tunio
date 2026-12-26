import Foundation

/// "Deleted “X” · Undo" with a timer: the thing disappears right away, but is only really deleted when the timer
/// runs out (or when another delete comes along). Undo puts it back exactly as it was.
@MainActor
final class Undo: ObservableObject {
    static let shared = Undo()
    static let seconds = 6.0

    struct Pending: Identifiable {
        let id = UUID()
        let message: String
        let started = Date()
        let undo: () -> Void
        let commit: () -> Void
    }
    @Published private(set) var pending: Pending?
    private var timer: Task<Void, Never>?

    /// Shows the bar. `undo` puts things back; `commit` does the permanent part (deleting files) when time is up.
    func offer(_ message: String, undo: @escaping () -> Void, commit: @escaping () -> Void = {}) {
        finish() // the previous one becomes permanent now
        let p = Pending(message: message, undo: undo, commit: commit)
        pending = p
        timer = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(Self.seconds * 1_000_000_000))
            guard !Task.isCancelled, self?.pending?.id == p.id else { return }
            self?.finish()
        }
    }

    func undo() {
        guard let p = pending else { return }
        timer?.cancel()
        pending = nil
        p.undo()
    }

    func finish() {
        guard let p = pending else { return }
        timer?.cancel()
        pending = nil
        p.commit()
    }
}
