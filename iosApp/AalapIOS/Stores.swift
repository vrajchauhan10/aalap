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
    /// "system" (follow the phone), "light" (warm cream) or "dark" (deep indigo).
    @Published var theme: String { didSet { d.set(theme, forKey: "theme") } }
    var colorScheme: ColorScheme? { theme == "light" ? .light : theme == "dark" ? .dark : nil }
    /// No internet right now (as on Android, there's no switch): only downloads play then. A
    /// switch used to stay on by mistake and skip every song even with internet.
    var offlineMode: Bool { !Connectivity.shared.online }
    /// The backup sources (no login), on by default and switchable as on Android.
    @Published var saavnOn: Bool { didSet { d.set(saavnOn, forKey: "saavnOn"); AalapCore.shared.saavnOn = saavnOn } }
    /// Minimal Home (on by default, as on Android): three sections up front, the rest under "More for you".
    @Published var minimalHome: Bool { didSet { d.set(minimalHome, forKey: "minimalHome") } }
    @Published var gaanaOn: Bool { didSet { d.set(gaanaOn, forKey: "gaanaOn"); AalapCore.shared.gaanaOn = gaanaOn } }
    /// Edit Home, as on Android (`HomeSections`): the sections' order and which are hidden. Aaj ka
    /// Aalap stays first and can't be hidden. Keys and names match Android's.
    @Published var homeOrder: [String] { didSet { d.set(homeOrder, forKey: "home.order") } }
    @Published var homeHidden: Set<String> { didSet { d.set(Array(homeHidden), forKey: "home.hidden") } }
    static let homeSections: [(key: String, name: String)] = [
        ("recent", "Recently played"), ("mixes", "Made for you"), ("more", "More to explore"),
    ]
    func homeLabel(_ key: String) -> String { Self.homeSections.first { $0.key == key }?.name ?? key }
    func resetHomeOrder() { homeOrder = Self.homeSections.map(\.key) }

    private init() {
        // Song videos start off, as on Android: the cover shows instead (and no video data is used).
        // Earlier versions had them on, so that's switched off once; turning it back on sticks.
        d.register(defaults: ["quality": 320, "songVideos": false, "autoplay": true, "checkUpdates": true, "saavnOn": true, "gaanaOn": true, "minimalHome": true])
        if !d.bool(forKey: "songVideosDefaultOff") {
            d.set(false, forKey: "songVideos")
            d.set(true, forKey: "songVideosDefaultOff")
        }
        quality = d.integer(forKey: "quality")
        songVideos = d.bool(forKey: "songVideos")
        autoplay = d.bool(forKey: "autoplay")
        checkUpdates = d.bool(forKey: "checkUpdates")
        d.removeObject(forKey: "offlineMode") // the old switch
        saavnOn = d.bool(forKey: "saavnOn")
        gaanaOn = d.bool(forKey: "gaanaOn")
        minimalHome = d.bool(forKey: "minimalHome")
        // A saved order keeps its sections; ones added in later versions go at the end.
        let known = Self.homeSections.map(\.key)
        let saved = (d.stringArray(forKey: "home.order") ?? []).filter { known.contains($0) }
        homeOrder = saved + known.filter { !saved.contains($0) }
        homeHidden = Set(d.stringArray(forKey: "home.hidden") ?? [])
        theme = d.string(forKey: "theme") ?? "dark"
        AalapCore.shared.maxKbps = Int32(quality)
        AalapCore.shared.saavnOn = saavnOn
        AalapCore.shared.gaanaOn = gaanaOn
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

    /// The ✕ in Search's Recently played. Playing the song again puts it back on top.
    func remove(_ t: AalapTrack) {
        tracks.removeAll { $0.id == t.id }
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

    /// Songs without a Spotify copy have ids like "aalap:123": the colon is swapped for a safe file name.
    private func file(for id: String) -> URL {
        folder.appendingPathComponent("\(id.replacingOccurrences(of: ":", with: "_")).m4a")
    }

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
    // The last mixes made (kept between openings) until new ones are built.
    private var cached: [AalapMix] = AalapMixes.shared.saved()
    private var builtAt = Date.distantPast
    var kept: [AalapMix] { cached }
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

/// Runs the weekly learning round (the shared `AalapTrainer`). iOS can't wake the app on a schedule,
/// so it runs when you leave the app (it keeps going while music plays) or after a few minutes in it,
/// and a cut-short round resumes next time. Weekly refreshes wait for Wi-Fi; the first round and new
/// languages run on any network.
///
/// It used to start the moment the app opened, right when Home was loading and you were picking a
/// song: its playlist reads and database writes competed with both (the learning database is used
/// one job at a time), and after a few days away a round was always due.
@MainActor
final class TrainerRunner {
    static let shared = TrainerRunner()
    private let monitor = NWPathMonitor()
    private var unmetered = true
    private var running = false
    private var lastCheck = Date.distantPast
    /// When the app last came on screen: the first minutes are left to Home and your songs.
    private var openedAt = Date.distantPast
    private static let quietAfterOpen: TimeInterval = 180
    private var pending: Task<Void, Never>?

    /// The app came on screen: a round may start once it's been open a few minutes.
    func appOpened() {
        openedAt = Date()
        pending?.cancel()
        pending = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(TrainerRunner.quietAfterOpen * 1_000_000_000))
            guard !Task.isCancelled else { return }
            self?.maybeRun()
        }
    }

    /// The app left the screen: a good moment (music keeps the app running in the background).
    func appLeft() {
        pending?.cancel()
        maybeRun()
    }

    /// Open and only just opened: wait.
    private var busyMoment: Bool {
        UIApplication.shared.applicationState == .active && Date().timeIntervalSince(openedAt) < TrainerRunner.quietAfterOpen
    }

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
                // Reopened meanwhile: give Home and your songs the first minutes, then carry on.
                while busyMoment { try? await Task.sleep(nanoseconds: 15_000_000_000) }
                let more = (try? await AalapTrainer.shared.runSlice(unmetered: unmetered, maxFeeds: 5, force: false))?.boolValue ?? false
                if !more { break }
            }
            running = false
            if bg != .invalid { UIApplication.shared.endBackgroundTask(bg) }
        }
    }
}

/// Your likes and Aalap playlists, kept on the iPhone with no account (as on Android). When you're logged in
/// to Spotify a like is also sent there. The data lives in the shared core (`AalapLibrary`), in Android's format.
@MainActor
final class LibraryStore: ObservableObject {
    static let shared = LibraryStore()
    @Published private(set) var likes: [AalapTrack] = []
    @Published private(set) var playlists: [AalapPlaylist] = []
    private let lib = AalapLibrary.shared

    private init() { reload() }

    func reload() {
        likes = lib.likes()
        playlists = lib.playlists()
    }

    func isLiked(_ id: String) -> Bool { likes.contains { $0.id == id } }

    /// Likes or unlikes [t] on the phone (and on Spotify when logged in); returns whether it's liked now.
    @discardableResult
    func setLiked(_ t: AalapTrack, _ liked: Bool, announce: Bool = true) -> Bool {
        lib.setLiked(t: t, liked: liked)
        reload()
        if liked { LikeCelebration.shared.burst(playingSong: LikeCelebration.shared.playingId == t.id) }
        if announce { Toaster.shared.show(liked ? "Added to Liked songs" : "Removed from Liked songs") }
        if AalapCore.shared.isLoggedIn() {
            Task { _ = try? await AalapCore.shared.setLiked(track: t, liked: liked) }
        }
        return liked
    }

    func toggleLike(_ t: AalapTrack) { setLiked(t, !isLiked(t.id)) }

    @discardableResult
    func create(_ name: String, with t: AalapTrack? = nil) -> String {
        let id = lib.createPlaylist(name: name, first: t)
        reload()
        Toaster.shared.show(t == nil ? "Created \"\(name)\"" : "Added to \(name)")
        return id
    }

    func add(_ t: AalapTrack, to p: AalapPlaylist) {
        let added = lib.addToPlaylist(id: p.id, t: t)
        reload()
        Toaster.shared.show(added ? "Added to \(p.name)" : "Already in \(p.name)")
    }

    func remove(_ trackId: String, from id: String) { lib.removeFromPlaylist(id: id, trackId: trackId); reload() }
    func move(in id: String, from: Int, to: Int) { lib.moveInPlaylist(id: id, from: Int32(from), to: Int32(to)); reload() }
    func rename(_ id: String, to name: String) { lib.renamePlaylist(id: id, name: name); reload() }
    func delete(_ id: String) { lib.deletePlaylist(id: id); reload() }
    func playlist(_ id: String) -> AalapPlaylist? { playlists.first { $0.id == id } }
}



/// Whether the phone has internet, from iOS's own network monitor: it says when the connection
/// changes, so nothing is checked on a timer. Counts as online until iOS first says otherwise.
@MainActor
final class Connectivity: ObservableObject {
    static let shared = Connectivity()
    @Published private(set) var online = true
    private let monitor = NWPathMonitor()

    private init() {
        monitor.pathUpdateHandler = { path in
            let up = path.status == .satisfied
            DispatchQueue.main.async { MainActor.assumeIsolated { if Connectivity.shared.online != up { Connectivity.shared.online = up } } }
        }
        monitor.start(queue: DispatchQueue(label: "aalap.network"))
    }
}
