import AVFoundation
import MediaPlayer
import WidgetKit
import SwiftUI
import AalapShared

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
    private var streamCache: [String: String] = [:]
    private var artwork: (id: String, art: MPMediaItemArtwork)?

    init() {
        av.automaticallyWaitsToMinimizeStalling = true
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
        startTicker()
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
        _ = core.start(tracks: tracks, startAt: Int32(i), shuffled: shuffle)
        sync()
        failuresInARow = 0
        load()
    }

    /// "Start radio": this song, then endless songs like it picked by the shared engine.
    func startRadio(_ t: AalapTrack) {
        play([t])
        Toaster.shared.show("Starting radio from \(t.title)")
        Task {
            let more = (try? await AalapCore.shared.smartNext(seed: t, count: 20, excludeIds: [t.id])) ?? []
            guard current?.id == t.id, !more.isEmpty else { return }
            _ = core.extend(tracks: more)
            sync()
        }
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

    func next() { apply(core.skipNext()) }

    /// Back restarts the song when it's past 3 seconds, otherwise goes to the song before
    /// (from History at the start of a queue), like Android.
    func previous() { apply(core.back(positionMs: Int64(position * 1000), restartFirst: true)) }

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
    }

    func resume() {
        guard current != nil else { return }
        if av.currentItem == nil { load(); return }
        try? AVAudioSession.sharedInstance().setActive(true)
        av.defaultRate = speed
        av.play()
        isPlaying = true
        updateNowPlaying()
    }

    func seek(to seconds: Double) {
        position = seconds
        av.seek(to: CMTime(seconds: seconds, preferredTimescale: 600)) { [weak self] _ in
            Task { @MainActor in self?.updateNowPlaying() }
        }
    }

    // MARK: Likes

    func toggleLike() {
        guard let t = current else { return }
        let want = !liked
        liked = want
        Task {
            let now = (try? await AalapCore.shared.setLiked(track: t, liked: want))?.boolValue ?? !want
            if current?.id == t.id { liked = now }
            if now != want { Toaster.shared.show("Couldn't update Liked Songs") }
            else { Toaster.shared.show(want ? "Added to Liked Songs" : "Removed from Liked Songs") }
        }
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
        if resumeAt != nil, current?.id != restoredId { resumeAt = nil }
        isLoading = true
        position = 0
        duration = Double(track.durationMs) / 1000
        liked = false
        av.pause()
        updateNowPlaying()
        History.shared.add(track)
        core.markStarted()
        DispatchQueue.global(qos: .utility).async { AalapCore.shared.recordPlay(t: track) }
        Task {
            let likedNow = (try? await AalapCore.shared.isLiked(trackId: track.id))?.boolValue ?? false
            if current?.id == track.id { liked = likedNow }
        }
        Task {
            // Downloaded songs play from the phone (works offline).
            var u: URL? = Downloads.shared.localURL(track.id)
            if u == nil && !Settings.shared.offlineMode {
                let url: String?
                if let cached = streamCache[track.id] {
                    url = cached
                } else {
                    url = (try? await AalapCore.shared.stream(track: track))?.url
                }
                u = url.flatMap(URL.init(string:))
                if let url { streamCache[track.id] = url }
            }
            guard id == loadID else { return } // another song was picked meanwhile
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
            if Settings.shared.autoplay, repeatMode == .off, index >= queue.count - 2 {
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
        } else {
            begin(AVPlayerItem(url: u))
        }
    }

    private func begin(_ item: AVPlayerItem) {
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.songEnded() }
        }
        av.replaceCurrentItem(with: item)
        try? AVAudioSession.sharedInstance().setActive(true)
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
        guard streamCache[next.id] == nil, Downloads.shared.localURL(next.id) == nil, !Settings.shared.offlineMode else { return }
        Task {
            if streamCache.count > 50 { streamCache.removeAll() } // keep it small
            if let s = try? await AalapCore.shared.stream(track: next) { streamCache[next.id] = s.url }
        }
    }

    private var extending = false
    /// The queue is ending: add songs like the last one (Spotify's song radio).
    private func extendWithRadio(thenPlay: Bool) async {
        guard !extending, let seed = queue.last else { return }
        extending = true
        defer { extending = false }
        let known = Set(queue.map(\.id))
        // The same engine as Android: Spotify's radio, ranked by your taste, the session's feel and your languages.
        var more = ((try? await AalapCore.shared.smartNext(seed: seed, count: 10, excludeIds: Array(known))) ?? []).filter { !known.contains($0.id) }
        if more.isEmpty {
            more = ((try? await AalapCore.shared.upNext(track: seed)) ?? []).filter { !known.contains($0.id) }
        }
        guard !more.isEmpty else {
            if thenPlay { pause(); Toaster.shared.show("End of queue") }
            return
        }
        _ = core.extend(tracks: more)
        sync()
        if thenPlay { apply(core.skipNext()) }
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
        ]
        if let a = artwork, a.id == t.id { info[MPMediaItemPropertyArtwork] = a.art }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        if artwork?.id != t.id, let url = URL(string: t.imageUrl), !t.imageUrl.isEmpty {
            let id = t.id
            Task {
                guard let (data, _) = try? await URLSession.shared.data(from: url), let img = UIImage(data: data) else { return }
                artwork = (id, MPMediaItemArtwork(boundsSize: img.size) { _ in img })
                if current?.id == id { updateNowPlaying() }
            }
        }
    }
}
