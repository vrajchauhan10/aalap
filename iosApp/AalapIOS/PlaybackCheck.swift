import AVFoundation
import AalapShared

/// A silent playback check, only when the app is started with "-checkPlayback" from a Mac
/// (`xcrun devicectl device process launch --console … -checkPlayback`). For the last few songs
/// played, it times each step (finding the audio, the player getting ready, the first sound) and
/// prints it. The player is muted and the sound session mixes with others, so it never makes a
/// sound and never interrupts a call or meeting. Never runs for anyone opening the app normally.
enum PlaybackCheck {
    static var asked: Bool { ProcessInfo.processInfo.arguments.contains("-checkPlayback") }
    /// No sound and never taking the phone's sound (the check, or "-muted" for screen tests).
    static let openPlayer = Notification.Name("aalap.check.openPlayer")
    static var muted: Bool { asked || ProcessInfo.processInfo.arguments.contains("-muted") }

    @MainActor static func runIfAsked() {
        guard asked else { return }
        Task { await run() }
    }

    @MainActor private static func run() async {
        try? AVAudioSession.sharedInstance().setCategory(.ambient, options: [.mixWithOthers])
        try? await Task.sleep(nanoseconds: 2_000_000_000)
        let songs = Array(History.shared.tracks.prefix(4))
        print("CHECK start: \(songs.count) songs")
        for t in songs {
            for avoid in ["", "JioSaavn"] { await check(t, avoid: avoid) }
        }
        await checkPlayer(songs)
        print("CHECK done")
    }

    @MainActor private static func check(_ t: AalapTrack, avoid: String) async {
        let t0 = Date()
        guard let s = try? await AalapCore.shared.streamAvoiding(track: t, avoid: avoid), let u = URL(string: s.url) else {
            print("CHECK \(t.title) [no \(avoid)]: not found after \(secs(t0)) — \(AalapCore.shared.lastError ?? "")")
            return
        }
        let found = secs(t0)
        let probe = await rangeProbe(u)
        let t1 = Date()
        let p = AVPlayer(playerItem: AVPlayerItem(url: u))
        p.isMuted = true; p.volume = 0
        var ready = "timeout"
        for _ in 0..<300 {
            if p.currentItem?.status == .readyToPlay { ready = secs(t1); break }
            if p.currentItem?.status == .failed { ready = "FAILED \(p.currentItem?.error?.localizedDescription ?? "")"; break }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        let t2 = Date()
        p.play()
        var sound = "timeout"
        for _ in 0..<300 {
            if p.timeControlStatus == .playing, p.currentTime().seconds > 0.2 { sound = secs(t2); break }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        p.pause()
        p.replaceCurrentItem(with: nil)
        print("CHECK \(t.title) [\(avoid.isEmpty ? "first choice" : "no " + avoid)]: \(s.source) \(s.kbps)kbps host=\(u.host ?? "") found=\(found) ready=\(ready) sound=\(sound) \(probe)")
    }

    /// The app's own player, muted: tap song N of a list, and the next button. Prints which song
    /// started (it must be the one tapped), how long until it played, and both times on screen.
    @MainActor private static func checkPlayer(_ songs: [AalapTrack]) async {
        guard let player = PlayerHandle.player, songs.count >= 3 else { print("CHECK player: no player or songs"); return }
        func wait(_ label: String, expect: String?) async {
            let t = Date()
            for _ in 0..<250 {
                if player.isPlaying, player.position > 0.5 { break }
                try? await Task.sleep(nanoseconds: 100_000_000)
            }
            let now = player.current?.title ?? "-"
            print("CHECK player \(label): playing=\(now) \(expect.map { $0 == now ? "(the one tapped ✓)" : "(WRONG, tapped \($0))" } ?? "") after=\(secs(t)) isPlaying=\(player.isPlaying) time=\(Int(player.position))/\(Int(player.duration)) source=\(player.sourceLabel) loading=\(player.isLoading)")
        }
        for i in [2, 0, 1] {
            player.play(songs, startAt: i)
            await wait("tap #\(i)", expect: songs[i].title)
        }
        // Open the full player for the rest, where the big cover and backdrop change.
        NotificationCenter.default.post(name: PlaybackCheck.openPlayer, object: nil)
        try? await Task.sleep(nanoseconds: 2_000_000_000)
        for _ in 0..<4 {
            // How long the screen can't move when the song changes: the change itself, then the
            // longest gap between frames over the next 2 s (60 frames a second = 16 ms each).
            let t = Date()
            player.next()
            let change = Date().timeIntervalSince(t) * 1000
            var worst = 0.0, last = Date()
            for _ in 0..<120 {
                try? await Task.sleep(nanoseconds: 16_000_000)
                worst = max(worst, Date().timeIntervalSince(last) * 1000); last = Date()
            }
            print("CHECK smooth: change=\(Int(change))ms worstFrameGap=\(Int(worst))ms")
            await wait("next", expect: nil)
        }
        player.pause()
    }

    /// How the server answers a small range request: 206 = the player can jump around the file;
    /// where the "moov" (the file's index) is: at the start = can play while downloading.
    private static func rangeProbe(_ u: URL) async -> String {
        guard u.scheme?.hasPrefix("http") == true else { return "local" }
        var r = URLRequest(url: u)
        r.setValue("bytes=0-65535", forHTTPHeaderField: "Range")
        let t = Date()
        guard let (data, resp) = try? await URLSession.shared.data(for: r), let h = resp as? HTTPURLResponse else { return "probe failed" }
        let moov = data.range(of: Data("moov".utf8)) != nil
        let total = h.value(forHTTPHeaderField: "Content-Range")?.split(separator: "/").last.map(String.init) ?? h.value(forHTTPHeaderField: "Content-Length") ?? "?"
        return "http=\(h.statusCode) type=\(h.value(forHTTPHeaderField: "Content-Type") ?? "?") size=\(total) moovAtStart=\(moov) first64k=\(secs(t))"
    }

    private static func secs(_ d: Date) -> String { String(format: "%.1fs", Date().timeIntervalSince(d)) }
}
