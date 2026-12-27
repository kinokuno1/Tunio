import Foundation
import CryptoKit
#if canImport(UIKit)
import UIKit
#else
import AppKit
#endif

/// Covers saved on the device, so downloaded songs and videos show their cover without internet.
/// A cover is saved when a song or video is downloaded; anything showing a cover checks here first.
enum CoverStore {
    static let folder: URL = {
        let f = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Covers")
        try? FileManager.default.createDirectory(at: f, withIntermediateDirectories: true)
        return f
    }()

    private static let memory = NSCache<NSString, PlatformImage>()

    private static func file(_ url: String) -> URL {
        let h = SHA256.hash(data: Data(url.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
        return folder.appendingPathComponent(h + ".img")
    }

    /// The saved cover for this address, if there is one.
    static func local(_ url: String?) -> URL? {
        guard let url, !url.isEmpty else { return nil }
        let f = file(url)
        return FileManager.default.fileExists(atPath: f.path) ? f : nil
    }

    /// The saved cover as an image (kept in memory once read).
    static func image(_ url: String?) -> PlatformImage? {
        guard let url, let f = local(url) else { return nil }
        if let m = memory.object(forKey: url as NSString) { return m }
        guard let img = PlatformImage(contentsOfFile: f.path) else { return nil }
        memory.setObject(img, forKey: url as NSString)
        return img
    }

    /// The cover's bytes: the saved copy, else from the internet.
    static func data(_ url: String?) async -> Data? {
        guard let url else { return nil }
        if let f = local(url), let d = try? Data(contentsOf: f) { return d }
        guard let u = URL(string: url) else { return nil }
        return try? await Net.get(u)
    }

    /// Saves the cover (does nothing if it's already saved or can't be fetched).
    static func save(_ url: String?) async {
        guard let url, local(url) == nil, let u = URL(string: url), u.scheme?.hasPrefix("http") == true,
              let d = try? await Net.get(u), PlatformImage(data: d) != nil else { return }
        try? d.write(to: file(url), options: .atomic)
    }
}

#if canImport(UIKit)
import SwiftUI
extension Image { init(platform: PlatformImage) { self.init(uiImage: platform) } }
#else
import SwiftUI
extension Image { init(platform: PlatformImage) { self.init(nsImage: platform) } }
#endif
