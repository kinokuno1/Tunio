import Foundation
#if canImport(UIKit)
import UIKit
#endif

/// Video mode (Settings): "Download video" on songs. The home server makes the MP4 (resolution and subtitles from
/// Settings; it has ffmpeg to join picture and sound), then Tunio downloads it to Files › Tunio › Videos, where the
/// Videos tab plays it offline.
///
/// Videos wait in a queue that is saved on the device, so a video still being made when Tunio is closed carries on
/// the next time it opens. Network drops and a restarting server only pause it: Tunio tries again until it's done.
@MainActor
final class VideoMode: ObservableObject {
    static let shared = VideoMode()
    static let heights = [360, 480, 720, 1080, 1440, 2160]
    static let subtitleChoices: [(String, String)] = [("", "Off"), ("auto", "Video's language"), ("en", "English"), ("fr", "French"),
                                                      ("de", "German"), ("es", "Spanish"), ("it", "Italian"), ("pt", "Portuguese")]

    @Published var on: Bool { didSet { UserDefaults.standard.set(on, forKey: "video.on") } }
    @Published var height: Int { didSet { UserDefaults.standard.set(height, forKey: "video.height") } }
    @Published var subs: String { didSet { UserDefaults.standard.set(subs, forKey: "video.subs") } }

    /// What's happening now: step 1 (the server makes it) or step 2 (this device downloads it), and how far.
    struct Progress: Equatable {
        enum Step { case making, downloading }
        var title: String
        var thumbnail: String?
        var step: Step
        var fraction: Double? // nil = no percentage yet
    }
    @Published private(set) var progress: Progress?
    @Published private(set) var waiting = 0

    /// A video saved on this device.
    struct Saved: Identifiable, Codable, Hashable {
        var file: String
        var title: String
        var artist: String
        var thumbnail: String?
        var id: String { file }
        var url: URL { VideoMode.folder.appendingPathComponent(file) }
        var bytes: Int64 { (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? Int64) ?? 0 }
    }
    @Published private(set) var saved: [Saved] = []
    private var hiding: Set<String> = [] // deleted, but still undoable

    nonisolated static var folder: URL {
        let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Videos")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }
    nonisolated private static var savedIndex: URL { folder.appendingPathComponent(".tunio-videos.json") }

    private struct Job: Codable { var track: Track; var height: Int; var subs: String; var serverId: String? }
    private var jobs: [Job] = []
    private var worker: Task<Void, Never>?
    private let fetcher = Fetcher()

    private init() {
        on = UserDefaults.standard.bool(forKey: "video.on")
        height = UserDefaults.standard.object(forKey: "video.height") as? Int ?? 720
        subs = UserDefaults.standard.string(forKey: "video.subs") ?? ""
        if let data = UserDefaults.standard.data(forKey: "video.queue"), let list = try? JSONDecoder().decode([Job].self, from: data) { jobs = list }
        waiting = jobs.count
        refreshSaved()
    }

    // MARK: queue

    func download(_ t: Track) {
        guard !HomeServer.shared.address.isEmpty else {
            Player.shared.message = "Video downloads go through your home server: set it up in Settings."
            return
        }
        guard !jobs.contains(where: { $0.track.id == t.id }) else { return }
        jobs.append(Job(track: t, height: height, subs: subs))
        persist()
        Player.shared.message = "The video of “\(t.title)” is on its way"
        resume()
    }

    /// Starts the queue (also called when Tunio opens, to finish videos from last time).
    func resume() {
        guard worker == nil, !jobs.isEmpty else { return }
        worker = Task { [weak self] in
            guard let self else { return }
            #if os(iOS)
            // A few extra minutes when you leave the app; if iOS stops it anyway, it continues the next time.
            let bg = UIApplication.shared.beginBackgroundTask(withName: "tunio-video")
            defer { UIApplication.shared.endBackgroundTask(bg) }
            #endif
            while let job = self.jobs.first {
                do {
                    try await self.make(job)
                } catch is CancellationError {
                    break
                } catch where Task.isCancelled {
                    break
                } catch {
                    Player.shared.message = "Couldn't make the video: \(error.localizedDescription)"
                }
                if !self.jobs.isEmpty { self.jobs.removeFirst() }
                self.persist()
            }
            self.progress = nil
            self.worker = nil
        }
    }

    private func persist() {
        UserDefaults.standard.set(try? JSONEncoder().encode(jobs), forKey: "video.queue")
        waiting = jobs.count
    }

    // MARK: making and downloading one video

    private struct Refused: LocalizedError { let errorDescription: String? }

    private var base: String {
        let a = HomeServer.shared.address
        return a.hasSuffix("/") ? String(a.dropLast()) : a
    }

    /// One request to the home server. Network problems throw URLError (tried again); a "no" throws Refused.
    private func call(_ path: String, body: Any? = nil) async throws -> (J, Int) {
        var req = URLRequest(url: URL(string: base + path)!, timeoutInterval: 30)
        for (k, v) in HomeServer.shared.authHeader { req.setValue(v, forHTTPHeaderField: k) }
        if let body {
            req.httpMethod = "POST"
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        let (data, resp) = try await Net.session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 401 { throw Refused(errorDescription: "wrong home server password") }
        if code >= 500 || code == 429 { throw URLError(.badServerResponse) }
        let json = (try? JSONSerialization.jsonObject(with: data)).map { J($0) } ?? J(NSNull())
        return (json, code)
    }

    /// Runs `block` until it works: network drops wait and try again (up to every 30 s).
    private func retrying<T>(_ block: () async throws -> T) async throws -> T {
        var wait: UInt64 = 2
        while true {
            do { return try await block() } catch let e as URLError {
                _ = e
                try await Task.sleep(nanoseconds: wait * 1_000_000_000)
                wait = min(wait * 2, 30)
            }
        }
    }

    private func make(_ job: Job) async throws {
        let t = job.track
        var serverId = job.serverId
        progress = Progress(title: t.title, thumbnail: t.thumbnail, step: .making, fraction: nil)
        while true {
            if serverId == nil {
                let body: [String: Any] = ["track": (try? JSONSerialization.jsonObject(with: JSONEncoder().encode(t))) ?? [:],
                                           "height": job.height, "subs": job.subs]
                let (j, code) = try await retrying { try await call("/api/video", body: body) }
                if code == 404 { throw Refused(errorDescription: "update your home server (install command) for videos") }
                guard let id = j["id"].string else { throw Refused(errorDescription: "the home server didn't start it") }
                serverId = id
                if let i = jobs.firstIndex(where: { $0.track.id == t.id }) { jobs[i].serverId = id; persist() }
            }
            try await Task.sleep(nanoseconds: 2_500_000_000)
            let (st, code) = try await retrying { try await call("/api/video/\(serverId!)") }
            if code == 404 { serverId = nil; continue } // the server restarted and forgot it: ask again
            let state = st["state"].string ?? ""
            let p = st["progress"].double ?? 0
            progress = Progress(title: t.title, thumbnail: t.thumbnail, step: .making,
                                fraction: state == "waiting" || state == "tools" ? nil : min(max(p, 0), 1))
            if state == "error" { throw Refused(errorDescription: st["error"].string ?? "the server couldn't make it") }
            if state == "done" {
                try await save(serverId!, name: st["name"].string ?? "\(t.title).mp4", track: t)
                return
            }
        }
    }

    /// Step 2: download the finished MP4 (the bar starts again from 0).
    private func save(_ serverId: String, name: String, track t: Track) async throws {
        progress = Progress(title: t.title, thumbnail: t.thumbnail, step: .downloading, fraction: 0)
        var req = URLRequest(url: URL(string: base + "/api/video/\(serverId)/file")!, timeoutInterval: 600)
        for (k, v) in HomeServer.shared.authHeader { req.setValue(v, forHTTPHeaderField: k) }
        let (tmp, _) = try await retrying {
            try await fetcher.download(req) { f in
                Task { @MainActor in self.progress?.fraction = f }
            }
        }
        let file = name.replacingOccurrences(of: "/", with: " ")
        let dest = Self.folder.appendingPathComponent(file)
        try? FileManager.default.removeItem(at: dest)
        try FileManager.default.moveItem(at: tmp, to: dest)
        var list = loadIndex().filter { $0.file != file }
        list.insert(Saved(file: file, title: t.title, artist: t.artist, thumbnail: t.thumbnail), at: 0)
        await CoverStore.save(t.thumbnail)
        writeIndex(list)
        refreshSaved()
        Player.shared.message = "Video saved: watch it in the Videos tab"
    }

    // MARK: saved videos

    private func loadIndex() -> [Saved] {
        (try? Data(contentsOf: Self.savedIndex)).flatMap { try? JSONDecoder().decode([Saved].self, from: $0) } ?? []
    }
    private func writeIndex(_ list: [Saved]) { try? JSONEncoder().encode(list).write(to: Self.savedIndex) }

    /// The videos in Files › Tunio › Videos (also ones copied there by hand).
    func refreshSaved() {
        let names = ((try? FileManager.default.contentsOfDirectory(atPath: Self.folder.path)) ?? [])
            .filter { ["mp4", "m4v", "mov"].contains(($0 as NSString).pathExtension.lowercased()) }
        let known = Dictionary(loadIndex().map { ($0.file, $0) }, uniquingKeysWith: { a, _ in a })
        var list = names.map { known[$0] ?? Saved(file: $0, title: ($0 as NSString).deletingPathExtension, artist: "", thumbnail: nil) }
        let order = loadIndex().map(\.file)
        list.sort { (order.firstIndex(of: $0.file) ?? Int.max, $0.title) < (order.firstIndex(of: $1.file) ?? Int.max, $1.title) }
        saved = list.filter { !hiding.contains($0.file) }
    }

    /// Deletes a saved video, with Undo (the file is only deleted when the timer runs out).
    func delete(_ v: Saved) {
        hiding.insert(v.file)
        refreshSaved()
        Undo.shared.offer("Deleted the video “\(v.title)”", undo: { [weak self] in
            self?.hiding.remove(v.file)
            self?.refreshSaved()
        }, commit: { [weak self] in
            guard let self else { return }
            try? FileManager.default.removeItem(at: v.url)
            self.writeIndex(self.loadIndex().filter { $0.file != v.file })
            self.hiding.remove(v.file)
            self.refreshSaved()
        })
    }

    /// Stops the video being made or downloaded, and the ones waiting.
    func cancel() {
        worker?.cancel()
        worker = nil
        fetcher.cancelAll()
        jobs.removeAll()
        persist()
        progress = nil
    }
}
