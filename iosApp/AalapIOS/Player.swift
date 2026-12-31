import AVFoundation
import MediaPlayer
import WidgetKit
import SwiftUI
import AalapShared
import os

/// What the player does with each song (finding its audio, starting, failing), for Console.app.
private let playLog = Logger(subsystem: "com.music.aalap.ios", category: "player")

/// One line about playback: to Console.app, and printed too during the silent check from a Mac.
private func trace(_ s: String) {
    playLog.notice("\(s, privacy: .public)")
    if PlaybackCheck.asked { print("TRACE \(s)") }
}

/// The same five modes as Android (numbers match the shared queue).
enum RepeatMode: Int { case off, list, listOnce, song, songOnce }

/// Playback: a queue of songs on AVPlayer, audio from downloads or the shared core (JioSaavn),
/// lock screen / Control Center / headphone controls, repeat, shuffle, speed, sleep timer,
/// and endless play (when the queue ends, Spotify's song radio adds more — as on Android).
@MainActor
final class Player: ObservableObject {
    @Published private(set) var queue: [AalapTrack] = []
    @Published private(set) var index = 0
    @Published private(set) var isPlaying = false
    @Published private(set) var isLoading = false
    @Published private(set) var position: Double = 0
    @Published private(set) var duration: Double = 0
    @Published private(set) var liked = false
    @Published private(set) var repeatMode: RepeatMode = .off
    @Published private(set) var shuffleOn = false
    @Published var speed: Float = 1 { didSet { av.defaultRate = speed; if isPlaying { av.rate = speed } } }
    /// Sleep timer: stops at this time, or at the end of the song.
    @Published private(set) var sleepAt: Date?
    @Published private(set) var sleepAtSongEnd = false
    /// Which steer button is on (-1 none, 0 calmer, 1 more energy, 2 same vibe, 3 something new), as on Android.
    @Published private(set) var steer: Int = -1
    /// Songs the engine added (not ones you chose): a steer button picks these again.
    private var autoIds = Set<String>()

    var current: AalapTrack? { queue.indices.contains(index) ? queue[index] : nil }
    var upcoming: [AalapTrack] { queue.indices.contains(index + 1) ? Array(queue[(index + 1)...]) : [] }

    /// The queue, shuffle, repeat and History rules are shared with Android (Kotlin `PlayerQueue`).
    private let core = AalapQueue()
    private let av = AVPlayer()
    private var loadID = 0
    private var endObserver: NSObjectProtocol?
    private var timeObserver: Any?
    private var failuresInARow = 0
    /// Where to start the restored song once it is played again (after the app was closed).
    private var resumeAt: Double?
    private var restoredId: String?
    private var sleepTask: Task<Void, Never>?
    /// Links already found for coming songs (the next one is looked up while this one plays).
    private var streamCache = LinkCache()
    private var queueStartedAt = Date.distantPast
    private var backAt = Date.distantPast
    /// Where each cached link is from ("JioSaavn · 320 kbps"), for the line under the title.
    private var sourceCache: [String: String] = [:]
    /// Where the current song plays from, as on Android's player ("YouTube · 130 kbps", "Downloaded").
    @Published private(set) var sourceLabel = ""
    private var artwork: (id: String, art: MPMediaItemArtwork)?

    static let shared = Player()

    private init() {
        av.automaticallyWaitsToMinimizeStalling = true
        // The silent check from a Mac: the real player, muted, without taking the phone's sound.
        if PlaybackCheck.muted { av.isMuted = true }
        // AirPlay: songs go to the chosen speaker or Apple TV, and keep playing there with the
        // screen locked (the session's long-form policy lets iOS hand the whole queue over).
        av.allowsExternalPlayback = true
        setUpRemoteCommands()
        restoreState()
        PlayerHandle.player = self
        NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
            // A call or alarm ended: carry on if iOS says we should.
            guard let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                  AVAudioSession.InterruptionType(rawValue: raw) == .ended,
                  let opts = note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt,
                  AVAudioSession.InterruptionOptions(rawValue: opts).contains(.shouldResume) else { return }
            Task { @MainActor in self?.resume() }
        }
        // How you're listening (Bluetooth, wired, speaker) steers the next picks, as on Android.
        // iOS says when it changes; nothing is checked on a timer.
        Player.noteAudioRoute()
        NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] note in
            Player.noteAudioRoute()
            // The car turned off or the headphones came out: iOS stops the sound, so pause properly
            // too (the button, lock screen and car show paused, and play resumes where it left off),
            // as Android does when the sound would jump to the speaker.
            if let raw = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
               AVAudioSession.RouteChangeReason(rawValue: raw) == .oldDeviceUnavailable {
                Task { @MainActor in if self?.isPlaying == true { self?.pause() } }
            }
        }
        // iOS restarted its sound system (rare, e.g. after a car's CarPlay/USB hiccup): set the
        // session up again so playback and the car controls keep working.
        NotificationCenter.default.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { [weak self] _ in
            try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default, policy: .longFormAudio)
            if !PlaybackCheck.muted { try? AVAudioSession.sharedInstance().setActive(true) }
            Task { @MainActor in self?.updateNowPlaying() }
        }
        startTicker()
    }

    private static func label(_ s: AalapStream) -> String {
        [s.source, s.kbps > 0 ? "\(s.kbps) kbps" : ""].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    private static func noteAudioRoute() {
        let ports = AVAudioSession.sharedInstance().currentRoute.outputs.map(\.portType)
        let bt: Set<AVAudioSession.Port> = [.bluetoothA2DP, .bluetoothLE, .bluetoothHFP, .carAudio, .airPlay]
        let wired: Set<AVAudioSession.Port> = [.headphones, .usbAudio, .lineOut]
        AalapEngineHost.shared.output = ports.contains(where: bt.contains) ? "bt"
            : ports.contains(where: wired.contains) ? "wired" : "speaker"
    }

    // MARK: Queue

    /// Copies the shared queue's state into what the screens show.
    private func sync() {
        queue = core.queue
        index = Int(core.index)
        shuffleOn = core.shuffle
        repeatMode = RepeatMode(rawValue: Int(core.repeat)) ?? .off
    }

    func play(_ tracks: [AalapTrack], startAt i: Int = 0, shuffle: Bool = false) {
        guard !tracks.isEmpty else { return }
        // A queue you chose yourself: an old steer belonged to the old queue.
        if tracks.count == 1 { AalapCore.shared.choseSong(t: tracks[0]) } else { AalapCore.shared.playingList(list: tracks, name: "") }
        startQueue(tracks, startAt: i, shuffle: shuffle)
    }

    private func startQueue(_ tracks: [AalapTrack], startAt i: Int, shuffle: Bool) {
        steer = -1
        autoIds.removeAll()
        queueStartedAt = Date()
        _ = core.start(tracks: tracks, startAt: Int32(i), shuffled: shuffle)
        sync()
        failuresInARow = 0
        load()
    }

    /**
     * A tap on a song in Liked Songs, Downloads or an artist's songs, as on Android: that song,
     * then songs that fit it with ones from the list mixed in now and then. Offline, or for a
     * list of three songs or fewer, the list plays in order (nothing to recommend from).
     */
    func playFromList(_ tracks: [AalapTrack], startAt i: Int, name: String) {
        guard tracks.indices.contains(i) else { return }
        if Settings.shared.offlineMode || tracks.count <= 3 { play(tracks, startAt: i); return }
        AalapCore.shared.choseFromList(t: tracks[i], list: tracks, name: name)
        startQueue([tracks[i]], startAt: 0, shuffle: false)
        Task { await extendWithRadio(thenPlay: false, count: 6) }
    }

    /**
     * Your feedback from a song's menu, as on Android: remembered for good, and it acts now.
     * "Less like this" and "Don't play" take the song (or the artist's songs) out of the queue,
     * skipping it if it's playing; the engine's picks after the current song are redone.
     */
    func feedback(_ t: AalapTrack, kind: String) {
        AalapTaste.shared.feedback(track: t, kind: kind)
        let gone: (AalapTrack) -> Bool = { s in
            switch kind {
            case "song", "less": return s.id == t.id
            case "artist": return AalapCore.shared.sameMainArtist(a: t.artists, b: s.artists)
            default: return false
            }
        }
        let ahead = Array(queue.suffix(from: min(index + 1, queue.count)))
        let hadPicks = ahead.contains { autoIds.contains($0.id) }
        // The engine's picks after this song are picked again with the feedback; yours stay.
        for s in ahead where gone(s) || autoIds.contains(s.id) { core.remove(trackId: s.id) }
        sync()
        Toaster.shared.show(["more": "More like this, coming up", "less": "Less like this from now on",
                             "song": "Won't play this song again",
                             "artist": "Won't play \(t.artists.components(separatedBy: ",").first ?? t.artists) again"][kind] ?? "")
        if let cur = current, kind != "more", gone(cur) {
            next()
        } else if hadPicks || queue.count - index <= 2 {
            Task { await extendWithRadio(thenPlay: false, count: 6) }
        }
    }

    /// "Start radio": this song, then endless songs like it picked by the shared engine.
    func startRadio(_ t: AalapTrack, announce: Bool = true) {
        play([t])
        if announce { Toaster.shared.show("Starting radio from \(t.title)") }
        // One search for the whole radio: loading the song used to start a second one alongside.
        Task { await extendWithRadio(thenPlay: false, count: 20) }
    }

    func playNext(_ t: AalapTrack) {
        if queue.isEmpty { play([t]); return }
        core.playNext(t: t)
        sync()
        Toaster.shared.show("Playing next: \(t.title)")
    }

    func addToQueue(_ t: AalapTrack) {
        if queue.isEmpty { play([t]); return }
        let added = core.addToQueue(t: t)
        sync()
        Toaster.shared.show(added ? "Added to queue: \(t.title)" : "Already in the queue")
    }

    func removeFromQueue(at i: Int) {
        guard queue.indices.contains(i), i != index else { return }
        core.remove(trackId: queue[i].id)
        sync()
    }

    func moveInQueue(from: Int, to: Int) {
        guard queue.indices.contains(from), from != index else { return }
        core.move(from: Int32(from), to: Int32(min(max(to, 0), queue.count - 1)))
        sync()
    }

    /// Shuffle reorders the queue once (the playing song stays first); off puts the list back.
    func toggleShuffle() { core.toggleShuffle(); sync() }

    /**
     * A steer button (Android's Calmer / More energy / Same vibe / Something new): the engine's songs
     * after this one are dropped and picked again that way; songs you queued yourself stay.
     * Tapping the button that's on goes back to the usual mix.
     */
    func steerTo(_ kind: Int) {
        let to = kind == steer ? -1 : kind
        AalapCore.shared.steer(kind: Int32(to))
        steer = to
        let names = ["calmer", "more energy", "same vibe", "something new"]
        Toaster.shared.show(to < 0 ? "Back to the usual mix" : "Next songs: \(names[to])")
        for t in queue.suffix(from: min(index + 1, queue.count)) where autoIds.contains(t.id) {
            core.remove(trackId: t.id)
        }
        sync()
        Task { await extendWithRadio(thenPlay: false) }
    }

    func cycleRepeat() { core.cycleRepeat(); sync() }

    /// Long-press choices: the "once" versions (loop the queue once, repeat this song once).
    func setRepeat(_ mode: RepeatMode) { core.setRepeat(mode: Int32(mode.rawValue)); sync() }

    func jump(to i: Int) {
        guard core.jump(i: Int32(i)) >= 0 else { return }
        sync()
        load()
    }

    /// Does what the shared queue says: play an index, ask for more songs, or restart the song.
    private func apply(_ step: Int32, afterEnd: Bool = false) {
        switch step {
        case Int32(AalapQueue.companion.RESTART):
            seek(to: 0)
        case Int32(AalapQueue.companion.EXTEND):
            if Settings.shared.autoplay {
                Task { await extendWithRadio(thenPlay: true) }
            } else {
                pause()
                seek(to: 0)
            }
        default:
            let same = Int(step) == index && current?.id == core.current?.id
            sync()
            if same && afterEnd { seek(to: 0); av.play(); isPlaying = true; updateNowPlaying() } else { load() }
        }
    }

    func next() { trace("next"); apply(core.skipNext()) }

    /// The song before, always (a swipe on the mini player; Back's restart is for the button).
    func previousSong() {
        backAt = Date()
        apply(core.back(positionMs: Int64(position * 1000), restartFirst: false))
    }

    /// Back restarts the song when it's past 3 seconds, otherwise goes to the song before
    /// (from History at the start of a queue), like Android.
    func previous() {
        backAt = Date()
        apply(core.back(positionMs: Int64(position * 1000), restartFirst: true))
    }

    /// Takes out queued engine picks after the current song (skip steering). Not right after Back:
    /// the song you left comes up again, so nothing is dropped.
    func dropSimilar(_ ids: [String]) {
        guard !ids.isEmpty, Date().timeIntervalSince(backAt) > 5 else { return }
        for id in ids where id != current?.id && autoIds.contains(id) { core.remove(trackId: id) }
        sync()
    }

    func toggle() { isPlaying ? pause() : resume() }

    func pause() {
        av.pause()
        isPlaying = false
        updateNowPlaying()
        saveState()
    }

    // MARK: Resume after the app was closed

    private static let saveKey = "playerState"

    /// Remembers the queue, the song and where you were (cheap: only when pausing, changing song, or leaving the app).
    func saveState() {
        guard current != nil else { return }
        let t = av.currentTime().seconds
        let pos = t.isFinite && av.currentItem != nil ? t : position
        // Keep the queue bounded: the songs around the current one.
        let from = max(0, index - 20), to = min(queue.count, index + 80)
        UserDefaults.standard.set([
            "queue": queue[from..<to].map(\.dict), "index": index - from, "position": pos,
            "repeat": Int(core.repeat), "shuffle": core.shuffle,
        ] as [String: Any], forKey: Player.saveKey)
    }

    /// Puts the last queue back, paused, so Play carries on from the same second.
    private func restoreState() {
        guard let st = UserDefaults.standard.dictionary(forKey: Player.saveKey),
              let raw = st["queue"] as? [[String: Any]] else { return }
        let tracks = raw.compactMap(AalapTrack.from)
        guard !tracks.isEmpty else { return }
        _ = core.start(tracks: tracks, startAt: Int32(min(st["index"] as? Int ?? 0, tracks.count - 1)), shuffled: false)
        core.setRepeat(mode: Int32(st["repeat"] as? Int ?? 0))
        sync()
        position = st["position"] as? Double ?? 0
        resumeAt = position > 3 ? position : nil
        restoredId = current?.id
        pushToWidget(current)
        duration = Double(current?.durationMs ?? 0) / 1000
        // The heart of the song left playing shows right away after reopening the app.
        if let t = current { liked = LibraryStore.shared.isLiked(t.id); LikeCelebration.shared.playingId = t.id }
    }

    func resume() {
        guard current != nil else { return }
        if av.currentItem == nil { load(); return }
        if !PlaybackCheck.muted { try? AVAudioSession.sharedInstance().setActive(true) }
        av.defaultRate = speed
        av.play()
        isPlaying = true
        updateNowPlaying()
    }

    /// Jump forward or back (the player's double tap on either side, car and headphone skip buttons).
    func skip(by seconds: Double) {
        let end = duration > 0 ? duration - 1 : .greatestFiniteMagnitude
        seek(to: min(max(0, position + seconds), end))
    }

    func seek(to seconds: Double) {
        position = seconds
        av.seek(to: CMTime(seconds: seconds, preferredTimescale: 600)) { [weak self] _ in
            Task { @MainActor in self?.updateNowPlaying() }
        }
    }

    // MARK: Likes

    /// Likes are kept on the phone (no account needed, as on Android) and sent to Spotify when logged in.
    func toggleLike() {
        guard let t = current else { return }
        liked = LibraryStore.shared.setLiked(t, !liked)
    }

    // MARK: Sleep timer

    func sleep(minutes: Int) {
        sleepTask?.cancel()
        sleepAtSongEnd = false
        let at = Date().addingTimeInterval(TimeInterval(minutes * 60))
        sleepAt = at
        sleepTask = Task {
            try? await Task.sleep(nanoseconds: UInt64(minutes) * 60 * 1_000_000_000)
            guard !Task.isCancelled else { return }
            pause()
            sleepAt = nil
        }
        Toaster.shared.show("Stopping in \(minutes) minutes")
    }

    func sleepAtEndOfSong() {
        sleepTask?.cancel()
        sleepAt = nil
        sleepAtSongEnd = true
        Toaster.shared.show("Stopping after this song")
    }

    func cancelSleep() {
        sleepTask?.cancel()
        sleepAt = nil
        sleepAtSongEnd = false
    }

    // MARK: Loading a song

    private func load() {
        guard let track = current else { return }
        loadID += 1
        let id = loadID
        playWhenExtended = false
        if resumeAt != nil, current?.id != restoredId { resumeAt = nil }
        isLoading = true
        sourceLabel = ""
        trace("load #\(id) \(track.title) offline=\(Settings.shared.offlineMode) eq=\(Sound.shared.active) cached=\(streamCache[track.id] != nil) downloaded=\(Downloads.shared.localURL(track.id) != nil)")
        position = 0
        duration = Double(track.durationMs) / 1000
        liked = LibraryStore.shared.isLiked(track.id)
        av.pause()
        updateNowPlaying()
        History.shared.add(track)
        CoverTint.shared.update(track.imageUrl)
        LikeCelebration.shared.playingId = track.id
        core.markStarted()
        let upcoming = Array(queue.suffix(from: min(index + 1, queue.count)))
        DispatchQueue.global(qos: .utility).async {
            AalapCore.shared.recordPlay(t: track, upcoming: upcoming) { drop in
                // You skipped a song the engine queued: the queued ones too much like it go too (Android's rule).
                DispatchQueue.main.async { MainActor.assumeIsolated { PlayerHandle.player?.dropSimilar(drop) } }
            }
        }
        // Liked on Spotify counts too (when logged in): it's added to the phone's likes.
        if AalapCore.shared.isLoggedIn() && !liked {
            Task {
                let onSpotify = (try? await AalapCore.shared.isLiked(trackId: track.id))?.boolValue ?? false
                if onSpotify, current?.id == track.id { liked = LibraryStore.shared.setLiked(track, true, announce: false) }
            }
        }
        Task {
            // Downloaded songs play from the phone (works offline).
            var u: URL? = Downloads.shared.localURL(track.id)
            var label = u == nil ? "" : "Downloaded"
            if u == nil && !Settings.shared.offlineMode {
                let url: String?
                if let cached = streamCache[track.id] {
                    url = cached
                    label = sourceCache[track.id] ?? ""
                } else {
                    let began = Date()
                    let s = try? await AalapCore.shared.stream(track: track)
                    url = s?.url
                    if let s { label = Player.label(s) }
                    trace("found \(track.title): \(label) in \(String(format: "%.1f", Date().timeIntervalSince(began)))s")
                }
                u = url.flatMap(URL.init(string:))
                if let url { streamCache[track.id] = url; sourceCache[track.id] = label }
            }
            guard id == loadID else { trace("load #\(id) replaced by #\(loadID)"); return } // another song was picked meanwhile
            trace("load #\(id) link=\(u.map { $0.host ?? $0.scheme ?? "?" } ?? "none") \(label) \(u == nil ? (AalapCore.shared.lastError ?? "") : "")")
            sourceLabel = label
            isLoading = false
            guard let u else {
                failuresInARow += 1
                Toaster.shared.show(Settings.shared.offlineMode ? "\"\(track.title)\" isn't downloaded — skipping" : "\"\(track.title)\" isn't available yet — skipping")
                if failuresInARow < 5 { next() } else { isPlaying = false }
                return
            }
            failuresInARow = 0
            start(URL: u, loadID: id)
            prefetchNext()
            // As on Android: with 3 or fewer songs left, the next ones are added (about once every
            // seven songs). A queue just started is still being filled by whatever started it.
            if Settings.shared.autoplay, repeatMode == .off, queue.count - 1 - index <= 3,
               Date().timeIntervalSince(queueStartedAt) > 45 || queue.count - 1 - index == 0 {
                Task { await extendWithRadio(thenPlay: false) }
            }
        }
    }

    /// Starts [u]. With Sound settings on, the item is built with the equalizer tap first (a short
    /// wait for the file's header); with them off it starts at once, as before.
    private func start(URL u: URL, loadID id: Int) {
        if Sound.shared.active {
            Task {
                let (item, _) = await Eq.item(for: u)
                guard id == loadID else { return }   // another song was picked meanwhile
                begin(item)
            }
        } else if let p = prepared, p.url == u {
            prepared = nil
            begin(AVPlayerItem(asset: p.asset))
        } else {
            begin(AVPlayerItem(url: u))
        }
    }

    /// The next song, opened ahead (its header or stream list already read), so the change of song
    /// is near-seamless in the car or on AirPlay. One at a time; dropped once used or replaced.
    private var prepared: (url: URL, asset: AVURLAsset)?

    private func prepare(_ u: URL) {
        guard prepared?.url != u, !Sound.shared.active else { return }
        let asset = AVURLAsset(url: u)
        prepared = (u, asset)
        asset.loadValuesAsynchronously(forKeys: ["playable", "duration"]) {}
    }

    private var statusWatch: NSKeyValueObservation?
    /// The song already given a second source after its first link failed.
    private var retriedFor: String?

    /// Watches the song actually start. A link can fail (expired, blocked, a format iOS won't
    /// play) or hang; before, that left the player at 0:00 / 0:00 for good. Now it asks for the
    /// song from another source, and if that fails too it moves on to the next song.
    private func watch(_ item: AVPlayerItem) {
        let id = loadID
        statusWatch = item.observe(\.status, options: [.new]) { [weak self] it, _ in
            Task { @MainActor in
                guard let self, id == self.loadID else { return }
                switch it.status {
                case .readyToPlay:
                    let d = it.duration.seconds
                    if d.isFinite, d > 0 { self.duration = d; self.updateNowPlaying() }
                    self.retriedFor = nil
                    trace("ready #\(id): \(self.sourceLabel)")
                case .failed:
                    self.streamFailed(it.error, loadID: id)
                default: break
                }
            }
        }
        // Playing but no sound after 15 s (a link that hangs): treat it as failed.
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 15_000_000_000)
            guard let self, id == self.loadID, self.isPlaying, self.av.timeControlStatus != .playing,
                  self.av.currentTime().seconds < 0.5 else { return }
            self.streamFailed(nil, loadID: id)
        }
    }

    private func streamFailed(_ error: Error?, loadID id: Int) {
        guard let track = current else { return }
        // Broken after it had played a while: the new link carries on from here (it started over).
        let playedTo = av.currentTime().seconds
        let bad = sourceLabel.components(separatedBy: " · ").first ?? ""
        trace("failed #\(id) \(track.title) from \(bad): \(error?.localizedDescription ?? "no sound after 15 s") \((error as NSError?)?.userInfo.description ?? "")")
        streamCache[track.id] = nil; sourceCache[track.id] = nil; prepared = nil
        func skip() {
            retriedFor = nil
            isLoading = false
            failuresInARow += 1
            Toaster.shared.show("Couldn't play \"\(track.title)\" — skipping")
            if failuresInARow < 5 { next() } else { pause() }
        }
        guard retriedFor != track.id, bad != "Downloaded", !Settings.shared.offlineMode else { skip(); return }
        retriedFor = track.id
        isLoading = true
        Task {
            let s = try? await AalapCore.shared.streamAvoiding(track: track, avoid: bad)
            guard id == loadID else { return }
            guard let s, let u = URL(string: s.url) else { skip(); return }
            trace("retry \(track.title) from \(Player.label(s))")
            streamCache[track.id] = s.url; sourceCache[track.id] = Player.label(s)
            sourceLabel = Player.label(s)
            isLoading = false
            if playedTo.isFinite, playedTo > 5 { resumeAt = playedTo }
            start(URL: u, loadID: id)
        }
    }

    private func begin(_ item: AVPlayerItem) {
        trace("begin #\(loadID)")
        watch(item)
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.songEnded() }
        }
        // Mid-song trouble (the link expired, the connection dropped, YouTube cut a long download):
        // before, the song just sat there, stuck. Now it gets a fresh link and carries on.
        let id = loadID
        troubleObservers.forEach(NotificationCenter.default.removeObserver)
        stallTask?.cancel()
        troubleObservers = [
            NotificationCenter.default.addObserver(forName: .AVPlayerItemPlaybackStalled, object: item, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.stalled(loadID: id) }
            },
            NotificationCenter.default.addObserver(forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.midSongTrouble("the stream broke", loadID: id) }
            },
        ]
        av.replaceCurrentItem(with: item)
        if !PlaybackCheck.muted { try? AVAudioSession.sharedInstance().setActive(true) }
        av.defaultRate = speed
        if let at = resumeAt {
            resumeAt = nil
            av.seek(to: CMTime(seconds: at, preferredTimescale: 600))
        }
        av.play()
        isPlaying = true
        updateNowPlaying()
        saveState()
    }

    private var troubleObservers: [NSObjectProtocol] = []
    private var stallTask: Task<Void, Never>?
    /// How often the current song was given a fresh link mid-way, and where it last stopped.
    private var recoveries = (id: "", count: 0, at: 0.0)

    /// Out of sound mid-song: iOS waits for more, which is right for a short dip, but a dead link
    /// never comes back. Still silent after 8 s: a fresh link.
    private func stalled(loadID id: Int) {
        guard id == loadID, av.currentTime().seconds > 0.5 else { return }  // the start has its own 15 s check
        trace("stall #\(id) at \(Int(av.currentTime().seconds))s")
        stallTask?.cancel()
        stallTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 8_000_000_000)
            guard let self, !Task.isCancelled, id == self.loadID, self.isPlaying, self.av.timeControlStatus != .playing else { return }
            self.midSongTrouble("no sound for 8 s", loadID: id)
        }
    }

    /// A fresh link for the song playing, carrying on from the same second, as Android does. A link
    /// that breaks again at the same spot is dead: then the usual path (another source, else skip).
    private func midSongTrouble(_ why: String, loadID id: Int) {
        guard id == loadID, let track = current, isPlaying, !isLoading else { return }
        let at = av.currentTime().seconds
        guard at.isFinite else { return }
        if recoveries.id != track.id { recoveries = (track.id, 0, -10) }
        guard recoveries.count < 3, at > recoveries.at + 5 else { streamFailed(nil, loadID: id); return }
        recoveries = (track.id, recoveries.count + 1, at)
        trace("trouble #\(id) \(track.title) at \(Int(at))s: \(why); fresh link")
        streamCache[track.id] = nil; sourceCache[track.id] = nil; prepared = nil
        if Downloads.shared.localURL(track.id) != nil || Settings.shared.offlineMode { return }
        isLoading = true
        Task {
            let s = try? await AalapCore.shared.stream(track: track)
            guard id == loadID else { return }
            isLoading = false
            guard let s, let u = URL(string: s.url) else { streamFailed(nil, loadID: id); return }
            streamCache[track.id] = s.url; sourceCache[track.id] = Player.label(s)
            sourceLabel = Player.label(s)
            if at > 2 { resumeAt = at }
            start(URL: u, loadID: id)
        }
    }

    private func songEnded() {
        if sleepAtSongEnd {
            sleepAtSongEnd = false
            pause()
            seek(to: 0)
            return
        }
        apply(core.onEnded(), afterEnd: true)
    }

    /// Looks up the next song's link now, so it starts without a pause.
    private func prefetchNext() {
        guard queue.indices.contains(index + 1) else { return }
        let next = queue[index + 1]
        // Its covers too, so the change of song shows them at once.
        CoverCache.shared.prefetch(AalapTrackRef(small: next.imageUrl, hd: AalapCore.shared.coverHd(url: next.imageUrl)))
        if let local = Downloads.shared.localURL(next.id) { prepare(local); return }
        if let cached = streamCache[next.id], let u = URL(string: cached) { prepare(u); return }
        guard !Settings.shared.offlineMode else { return }
        Task {
            if streamCache.count > 50 { streamCache.removeAll(); sourceCache.removeAll() } // keep it small
            if let s = try? await AalapCore.shared.stream(track: next) {
                streamCache[next.id] = s.url; sourceCache[next.id] = Player.label(s)
                if let u = URL(string: s.url), queue.indices.contains(index + 1), queue[index + 1].id == next.id { prepare(u) }
            }
        }
    }

    /// The song whose radio is being found now (nil: none).
    private var extendingSeed: String?
    /// The queue ran out while its radio was still being found: play as soon as it's there.
    private var playWhenExtended = false

    /// The queue is ending: add songs like the last one (Spotify's song radio).
    private func extendWithRadio(thenPlay: Bool, count: Int32 = 10) async {
        guard let seed = queue.last else { return }
        if thenPlay { playWhenExtended = true }
        // Already on it. (A song that ended meanwhile used to stop the music here for good.)
        guard extendingSeed != seed.id else { return }
        extendingSeed = seed.id
        defer { if extendingSeed == seed.id { extendingSeed = nil } }
        let known = Set(queue.map(\.id))
        // The same engine as Android (YouTube Music, Spotify and JioSaavn radios, ranked by your taste,
        // the session's feel and your languages). Each song joins the queue as soon as it's picked, as
        // on Android: waiting for the whole batch left "Up next" empty for ~40 s.
        var added = 0
        _ = try? await AalapCore.shared.smartNextEach(seed: seed, count: count, excludeIds: Array(known)) { [weak self] t in
            // Called from the engine; queued in order onto the main thread, where the queue lives.
            DispatchQueue.main.async { MainActor.assumeIsolated { if self?.addPicked(t, seed: seed.id) == true { added += 1 } } }
        }
        // Let the songs handed over above join first.
        await withCheckedContinuation { c in DispatchQueue.main.async { c.resume() } }
        if added == 0, extendingSeed == seed.id {
            let more = ((try? await AalapCore.shared.upNext(track: seed)) ?? []).filter { !known.contains($0.id) }
            for t in more { if addPicked(t, seed: seed.id) { added += 1 } }
        }
        if added == 0, extendingSeed == seed.id, queue.contains(where: { $0.id == seed.id }), playWhenExtended {
            playWhenExtended = false
            pause(); Toaster.shared.show("End of queue")
        }
    }

    /** Adds one picked song after the queue; false when it no longer belongs (you started something else) or is already there. */
    private func addPicked(_ t: AalapTrack, seed: String) -> Bool {
        // You started something else meanwhile: this song belongs to the old queue.
        guard extendingSeed == seed, queue.contains(where: { $0.id == seed }),
              !queue.contains(where: { $0.id == t.id }) else { return false }
        _ = core.extend(tracks: [t])
        autoIds.insert(t.id)
        sync()
        if playWhenExtended {
            playWhenExtended = false
            apply(core.skipNext())
        }
        return true
    }

    // MARK: Progress (1 Hz, only while the app is on screen)

    func setScreenVisible(_ visible: Bool) {
        visible ? startTicker() : stopTicker()
        if visible, av.currentTime().seconds.isFinite { position = av.currentTime().seconds }
    }

    private func startTicker() {
        guard timeObserver == nil else { return }
        timeObserver = av.addPeriodicTimeObserver(forInterval: CMTime(seconds: 1, preferredTimescale: 1), queue: .main) { [weak self] t in
            Task { @MainActor in
                guard let self else { return }
                if t.seconds.isFinite { self.position = t.seconds }
                if let d = self.av.currentItem?.duration.seconds, d.isFinite, d > 0 { self.duration = d }
            }
        }
    }

    private func stopTicker() {
        if let timeObserver { av.removeTimeObserver(timeObserver) }
        timeObserver = nil
    }

    // MARK: Lock screen, Control Center, headphones

    private func setUpRemoteCommands() {
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { [weak self] _ in self?.resume(); return .success }
        c.pauseCommand.addTarget { [weak self] _ in self?.pause(); return .success }
        c.togglePlayPauseCommand.addTarget { [weak self] _ in self?.toggle(); return .success }
        c.nextTrackCommand.addTarget { [weak self] _ in self?.next(); return .success }
        c.previousTrackCommand.addTarget { [weak self] _ in self?.previous(); return .success }
        c.changePlaybackPositionCommand.addTarget { [weak self] e in
            guard let e = e as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.seek(to: e.positionTime)
            return .success
        }
        c.likeCommand.isEnabled = false
    }

    /// Hands the song to the home-screen widget, only when the song or play/pause changed.
    private var widgetState: SharedNowPlaying?
    private func pushToWidget(_ t: AalapTrack?) {
        let v = SharedNowPlaying(
            title: t?.title ?? "", artist: t?.artists ?? "", imageUrl: t?.imageUrl ?? "", isPlaying: isPlaying,
            recent: History.shared.tracks.prefix(4).map(\.imageUrl)
        )
        guard v != widgetState else { return }
        widgetState = v
        if SharedNowPlaying.write(v) { WidgetCenter.shared.reloadAllTimelines() }
    }

    private func updateNowPlaying() {
        pushToWidget(current)
        guard let t = current else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: t.title,
            MPMediaItemPropertyArtist: t.artists,
            MPMediaItemPropertyAlbumTitle: t.album,
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: av.currentTime().seconds.isFinite ? av.currentTime().seconds : 0,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? Double(speed) : 0.0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: 1.0,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
            // Cars and the lock screen show "3 of 30".
            MPNowPlayingInfoPropertyPlaybackQueueIndex: index,
            MPNowPlayingInfoPropertyPlaybackQueueCount: queue.count,
        ]
        if let a = artwork, a.id == t.id { info[MPMediaItemPropertyArtwork] = a.art }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        // The lock screen shows the cover big too: the 640 px copy, not the 300 px list one.
        if artwork?.id != t.id, !t.imageUrl.isEmpty {
            let id = t.id, hd = AalapCore.shared.coverHd(url: t.imageUrl)
            Task {
                // The player's own cached copy: no second download.
                guard let img = await CoverCache.shared.image(hd, px: 1000) else { return }
                artwork = (id, MPMediaItemArtwork(boundsSize: img.size) { _ in img })
                if current?.id == id { updateNowPlaying() }
            }
        }
    }
}

/// Song links found earlier, forgotten after two hours. YouTube's expire after about six, and the
/// iPhone keeps Aalap paused in memory for days: an old link failed, and the song sat silent until
/// the 15 s check gave up on it.
struct LinkCache {
    private var links: [String: (url: String, at: Date)] = [:]
    var count: Int { links.count }
    subscript(id: String) -> String? {
        get {
            guard let l = links[id], Date().timeIntervalSince(l.at) < 2 * 3600 else { return nil }
            return l.url
        }
        set { links[id] = newValue.map { ($0, Date()) } }
    }
    mutating func removeAll() { links.removeAll() }
}
