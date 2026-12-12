import Foundation
import SwiftUI
import Network
import AalapShared

// MARK: - Saving songs (Kotlin AalapTrack isn't Codable, so it's stored as a small dictionary)

extension AalapTrack {
    var dict: [String: Any] {
        ["id": id, "title": title, "artists": artists, "album": album, "imageUrl": imageUrl,
         "durationMs": durationMs, "explicit": explicit_, "artistId": artistId]
    }

    static func from(_ d: [String: Any]) -> AalapTrack? {
        guard let id = d["id"] as? String, let title = d["title"] as? String else { return nil }
        return AalapTrack(
            id: id, title: title,
            artists: d["artists"] as? String ?? "",
            album: d["album"] as? String ?? "",
            imageUrl: d["imageUrl"] as? String ?? "",
            durationMs: (d["durationMs"] as? NSNumber)?.int64Value ?? 0,
            explicit: d["explicit"] as? Bool ?? false,
            artistId: d["artistId"] as? String ?? ""
        )
    }
}

// MARK: - Settings

@MainActor
final class Settings: ObservableObject {
    static let shared = Settings()
    private let d = UserDefaults.standard

    /// Streaming quality cap, kbps (320 / 160 / 96).
    @Published var quality: Int { didSet { d.set(quality, forKey: "quality"); AalapCore.shared.maxKbps = Int32(quality) } }
    /// Spotify Canvas: the short looping video behind the player.
    @Published var songVideos: Bool { didSet { d.set(songVideos, forKey: "songVideos") } }
    /// Keep the queue going with similar songs when it ends.
    @Published var autoplay: Bool { didSet { d.set(autoplay, forKey: "autoplay") } }
    @Published var checkUpdates: Bool { didSet { d.set(checkUpdates, forKey: "checkUpdates") } }
    /// Only play downloaded songs (no data used, nothing looked up online).
    /// "system" (follow the phone), "light" (warm cream) or "dark" (deep indigo).
    @Published var theme: String { didSet { d.set(theme, forKey: "theme") } }
    var colorScheme: ColorScheme? { theme == "light" ? .light : theme == "dark" ? .dark : nil }
    @Published var offlineMode: Bool { didSet { d.set(offlineMode, forKey: "offlineMode") } }

    private init() {
        d.register(defaults: ["quality": 320, "songVideos": true, "autoplay": true, "checkUpdates": true])
        quality = d.integer(forKey: "quality")
        songVideos = d.bool(forKey: "songVideos")
        autoplay = d.bool(forKey: "autoplay")
        checkUpdates = d.bool(forKey: "checkUpdates")
        offlineMode = d.bool(forKey: "offlineMode")
        theme = d.string(forKey: "theme") ?? "dark"
        AalapCore.shared.maxKbps = Int32(quality)
    }
}

// MARK: - Recently played

@MainActor
final class History: ObservableObject {
    static let shared = History()
    @Published private(set) var tracks: [AalapTrack] = []
    private let key = "history"

    private init() {
        tracks = (UserDefaults.standard.array(forKey: key) as? [[String: Any]] ?? []).compactMap(AalapTrack.from)
    }

    func add(_ t: AalapTrack) {
        tracks.removeAll { $0.id == t.id }
        tracks.insert(t, at: 0)
        if tracks.count > 200 { tracks.removeLast(tracks.count - 200) } // bounded
        UserDefaults.standard.set(tracks.map(\.dict), forKey: key)
    }

    func clear() {
        tracks = []
        UserDefaults.standard.removeObject(forKey: key)
    }
}

// MARK: - Downloads (offline listening)

@MainActor
final class Downloads: ObservableObject {
    static let shared = Downloads()
    @Published private(set) var tracks: [AalapTrack] = []
    /// Songs downloading now.
    @Published private(set) var active: Set<String> = []

    private let key = "downloads"
    private let folder: URL = {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let f = base.appendingPathComponent("Downloads", isDirectory: true)
        try? FileManager.default.createDirectory(at: f, withIntermediateDirectories: true)
        // Not backed up to iCloud: they can be downloaded again.
        var v = URLResourceValues(); v.isExcludedFromBackup = true
        var u = f; try? u.setResourceValues(v)
        return f
    }()

    private init() {
        tracks = (UserDefaults.standard.array(forKey: key) as? [[String: Any]] ?? []).compactMap(AalapTrack.from)
            .filter { FileManager.default.fileExists(atPath: file(for: $0.id).path) }
    }

    private func file(for id: String) -> URL { folder.appendingPathComponent("\(id).m4a") }

    func localURL(_ id: String) -> URL? {
        let f = file(for: id)
        return FileManager.default.fileExists(atPath: f.path) ? f : nil
    }

    func isDownloaded(_ id: String) -> Bool { tracks.contains { $0.id == id } }

    func download(_ list: [AalapTrack]) {
        for t in list { download(t) }
    }

    func download(_ t: AalapTrack) {
        guard !isDownloaded(t.id), !active.contains(t.id) else { return }
        active.insert(t.id)
        Task {
            defer { active.remove(t.id) }
            guard let s = try? await AalapCore.shared.stream(track: t), let url = URL(string: s.url),
                  let (tmp, resp) = try? await URLSession.shared.download(from: url),
                  (resp as? HTTPURLResponse)?.statusCode ?? 0 < 300 else {
                Toaster.shared.show("Couldn't download \"\(t.title)\"")
                return
            }
            let dest = file(for: t.id)
            try? FileManager.default.removeItem(at: dest)
            guard (try? FileManager.default.moveItem(at: tmp, to: dest)) != nil else { return }
            tracks.insert(t, at: 0)
            save()
        }
    }

    func remove(_ t: AalapTrack) {
        try? FileManager.default.removeItem(at: file(for: t.id))
        tracks.removeAll { $0.id == t.id }
        save()
    }

    private func save() { UserDefaults.standard.set(tracks.map(\.dict), forKey: key) }

    var totalBytes: Int64 {
        tracks.reduce(0) { sum, t in
            sum + ((try? FileManager.default.attributesOfItem(atPath: file(for: t.id).path)[.size] as? Int64) ?? 0)
        }
    }
}

// MARK: - Short messages

@MainActor
final class Toaster: ObservableObject {
    static let shared = Toaster()
    @Published var message: String?
    func show(_ m: String) { withAnimation { message = m } }
}

// MARK: - Updates (GitHub releases → SideStore)

@MainActor
final class Updater: ObservableObject {
    static let shared = Updater()
    @Published var available: AalapUpdate? { didSet { dismissed = false } }
    @Published var checking = false
    /// "Later" hides the popup until the next check finds something.
    @Published var dismissed = false

    static var currentVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
    }

    /// Asks GitHub at most every 6 hours (as Android does), unless [force].
    func check(force: Bool = false) async {
        let last = UserDefaults.standard.double(forKey: "updateCheckedAt")
        guard force || (Settings.shared.checkUpdates && Date().timeIntervalSince1970 - last > 6 * 3600) else { return }
        checking = true
        defer { checking = false }
        UserDefaults.standard.set(Date().timeIntervalSince1970, forKey: "updateCheckedAt")
        available = try? await AalapCore.shared.checkForUpdate(currentVersion: Self.currentVersion)
        if force && available == nil { Toaster.shared.show("Aalap is up to date (\(Self.currentVersion))") }
    }

    /// Opens SideStore to install the new build; without SideStore, the release page.
    func install(_ u: AalapUpdate) {
        let encoded = u.ipaUrl.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? u.ipaUrl
        if let side = URL(string: "sidestore://install?url=\(encoded)"), UIApplication.shared.canOpenURL(side) {
            UIApplication.shared.open(side)
        } else if let alt = URL(string: "altstore://install?url=\(encoded)"), UIApplication.shared.canOpenURL(alt) {
            UIApplication.shared.open(alt)
        } else if let page = URL(string: u.pageUrl) {
            UIApplication.shared.open(page)
        }
    }
}


// MARK: - Made for you

/// Keeps the home mixes for 3 hours (they cost network and CPU to build), and rebuilds them when you ask.
@MainActor
final class MixStore {
    static let shared = MixStore()
    private var cached: [AalapMix] = []
    private var builtAt = Date.distantPast
    private var building = false

    func mixes(recent: [AalapTrack], force: Bool = false) async -> [AalapMix] {
        if !force, !cached.isEmpty, Date().timeIntervalSince(builtAt) < 3 * 3600 { return cached }
        guard !recent.isEmpty, !building else { return cached }
        building = true
        defer { building = false }
        let built = (try? await AalapMixes.shared.build(recent: Array(recent.prefix(40)), perMix: 25)) ?? []
        if !built.isEmpty { cached = built; builtAt = Date() }
        return cached
    }
}


// MARK: - Weekly learning

/// Runs the weekly learning round (the shared `AalapTrainer`) when the app opens. iOS can't wake the
/// app on a schedule, so each opening reads a few playlists and a cut-short round resumes next time.
/// Weekly refreshes wait for Wi-Fi; the first round and new languages run on any network.
@MainActor
final class TrainerRunner {
    static let shared = TrainerRunner()
    private let monitor = NWPathMonitor()
    private var unmetered = true
    private var running = false
    private var lastCheck = Date.distantPast

    private init() {
        monitor.pathUpdateHandler = { [weak self] path in
            let free = !path.isExpensive && !path.isConstrained
            Task { @MainActor in self?.unmetered = free }
        }
        monitor.start(queue: DispatchQueue(label: "aalap.path"))
    }

    func maybeRun() {
        // Checked at most every 30 minutes: nothing runs per song or in a loop.
        guard !running, Date().timeIntervalSince(lastCheck) > 1800, AalapTrainer.shared.isDue() else { return }
        lastCheck = Date()
        running = true
        var bg = UIBackgroundTaskIdentifier.invalid
        bg = UIApplication.shared.beginBackgroundTask { [weak self] in
            // iOS ran out of time: the round resumes at the next opening.
            self?.running = false
            UIApplication.shared.endBackgroundTask(bg)
        }
        Task {
            while true {
                let more = (try? await AalapTrainer.shared.runSlice(unmetered: unmetered, maxFeeds: 5, force: false))?.boolValue ?? false
                if !more { break }
            }
            running = false
            if bg != .invalid { UIApplication.shared.endBackgroundTask(bg) }
        }
    }
}
