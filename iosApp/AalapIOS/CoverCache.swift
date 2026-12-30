import SwiftUI
import UIKit
import CoreImage

/// Song covers, downloaded once and kept ready in memory (bounded), shrunk to the size they're
/// shown at. Before, every song change downloaded the cover about five times (mini player, big
/// cover, blurred backdrop, glow colour, lock screen) and each spot flashed empty first; the
/// "Recently played" rows did the same for every cover in them. Now a change is instant once a
/// cover has been seen, and the next song's covers are loaded while the current one plays.
final class CoverCache: @unchecked Sendable {
    static let shared = CoverCache()
    private let cache: NSCache<NSString, UIImage> = {
        let c = NSCache<NSString, UIImage>()
        c.countLimit = 150
        c.totalCostLimit = 48 * 1024 * 1024 // ~48 MB of pixels at most; iOS empties it when memory is short
        return c
    }()
    private let lock = NSLock()
    private var inFlight: [String: Task<UIImage?, Never>] = [:]
    private let ci = CIContext(options: [.useSoftwareRenderer: false])

    private func key(_ url: String, _ px: Int, _ blur: Bool) -> String { "\(CoverCache.bucket(px))\(blur ? "b" : "")|\(url)" }

    /// A few fixed sizes, so a cover loaded ahead for one spot is the same copy another asks for.
    static func bucket(_ px: Int) -> Int { [64, 150, 300, 600, 1000, 1400].first { $0 >= px } ?? 1400 }

    /// Already in memory: shown at once, no flash.
    func cached(_ url: String, px: Int, blurred: Bool = false) -> UIImage? {
        cache.object(forKey: key(url, px, blurred) as NSString)
    }

    /// The cover at about [px] pixels on its longest side (blurred for the player's backdrop).
    /// One download per address at a time, however many places ask.
    func image(_ url: String, px: Int, blurred: Bool = false) async -> UIImage? {
        guard !url.isEmpty else { return nil }
        let k = key(url, px, blurred)
        if let hit = cache.object(forKey: k as NSString) { return hit }
        lock.lock()
        if let t = inFlight[k] { lock.unlock(); return await t.value }
        let task = Task.detached(priority: .userInitiated) { [self] () -> UIImage? in
            let img: UIImage?
            if blurred {
                img = await self.image(url, px: px).flatMap { self.blur($0) }
            } else {
                guard let u = URL(string: url), let (data, _) = try? await URLSession.shared.data(from: u),
                      let full = UIImage(data: data) else { return nil }
                let side = max(full.size.width * full.scale, full.size.height * full.scale)
                let target = CGFloat(CoverCache.bucket(px))
                img = side > target * 1.2
                    ? (await full.byPreparingThumbnail(ofSize: CGSize(width: target, height: target * full.size.height / max(full.size.width, 1))))
                    : (await full.byPreparingForDisplay()) ?? full
            }
            if let img {
                let cost = Int(img.size.width * img.scale * img.size.height * img.scale * 4)
                self.cache.setObject(img, forKey: k as NSString, cost: cost)
            }
            return img
        }
        inFlight[k] = task
        lock.unlock()
        let out = await task.value
        lock.lock(); inFlight[k] = nil; lock.unlock()
        return out
    }

    /// A soft blur made once from a small copy, so the player's backdrop costs nothing per frame
    /// (it was a live 60-point blur over the full-size cover).
    private func blur(_ img: UIImage) -> UIImage? {
        guard let cg = img.cgImage else { return nil }
        let input = CIImage(cgImage: cg)
        guard let out = input.clampedToExtent().applyingGaussianBlur(sigma: Double(min(input.extent.width, input.extent.height)) * 0.08)
            .cropped(to: input.extent) as CIImage?,
              let res = ci.createCGImage(out, from: input.extent) else { return nil }
        return UIImage(cgImage: res)
    }

    /// Warms the covers a song will need, while the one before it plays.
    func prefetch(_ t: AalapTrackRef) {
        Task.detached(priority: .utility) {
            _ = await self.image(t.small, px: 150)
            _ = await self.image(t.hd, px: 1000)
            _ = await self.image(t.small, px: 64, blurred: true)
        }
    }
}

/// The cover addresses a song uses (list size and the large one).
struct AalapTrackRef { let small: String; let hd: String }

/// A cover that keeps showing the last picture until the new one is ready (then crossfades),
/// so a song change never flashes an empty box.
struct CoverImage: View {
    let url: String
    let px: Int
    var blurred = false
    var placeholder = true
    @State private var shown: UIImage?
    @State private var shownURL = ""

    var body: some View {
        ZStack {
            if let shown {
                Image(uiImage: shown).resizable().scaledToFill()
                    .transition(.opacity)
                    .id(shownURL)
            } else if placeholder {
                ZStack {
                    Color.white.opacity(0.08)
                    Image(systemName: "music.note").foregroundStyle(.secondary)
                }
            }
        }
        .animation(.easeInOut(duration: 0.25), value: shownURL)
        .task(id: url) {
            if let hit = CoverCache.shared.cached(url, px: px, blurred: blurred) {
                shown = hit; shownURL = url; return
            }
            if let img = await CoverCache.shared.image(url, px: px, blurred: blurred), !Task.isCancelled {
                shown = img; shownURL = url
            }
        }
    }
}
