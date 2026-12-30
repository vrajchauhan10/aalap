import SwiftUI
import AVKit
import AalapShared

/// The bar above the tabs: what's playing, play/pause, next. Tap to open the player.
struct MiniPlayer: View {
    @EnvironmentObject private var player: Player
    @Binding var showPlayer: Bool
    /// The player zooms out of this bar (iOS 18+), as Android's grows out of its mini player.
    var zoom: Namespace.ID? = nil
    var zoomID = "mini"
    /// How far the song is dragged sideways (Android: swipe left = next, right = previous).
    @State private var swipe: CGFloat = 0
    private let swipeNeeded: CGFloat = 72

    var body: some View {
        if let t = player.current {
            // Android's mini player: a dark card, cover, title and artists, a round saffron play button.
            HStack(spacing: 12) {
                HStack(spacing: 12) {
                    Artwork(url: t.imageUrl, size: 50)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(t.title).font(.subheadline.weight(.semibold)).foregroundStyle(Theme.text).lineLimit(1)
                        Text(t.artists).font(.caption).foregroundStyle(Theme.muted).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                }
                // The song slides with your finger and fades as it goes.
                .offset(x: swipe)
                .opacity(1 - min(0.6, abs(swipe) / 300))
                .contentShape(Rectangle())
                .gesture(swipeGesture)
                // Like from the bar, as Android's (+): a tick once it's in your likes.
                Button { player.toggleLike() } label: {
                    Image(systemName: player.liked ? "checkmark.circle.fill" : "plus.circle")
                        .font(.title3).foregroundStyle(player.liked ? Theme.accent : Theme.text)
                        .frame(width: 36, height: 36)
                        .contentTransition(.symbolEffect(.replace))
                }
                .accessibilityLabel(player.liked ? "Unlike" : "Like")
                Button { player.next() } label: {
                    Image(systemName: "forward.fill").font(.body).foregroundStyle(Theme.text).frame(width: 36, height: 36)
                }
                if player.isLoading {
                    ProgressView().tint(Theme.accent).frame(width: 44, height: 44)
                } else {
                    Button { player.toggle() } label: {
                        Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                            .font(.title3).foregroundStyle(.white)
                            .frame(width: 44, height: 44)
                            .background(Circle().fill(Theme.accent))
                    }
                }
            }
            .padding(.horizontal, 10).padding(.vertical, 8)
            // Frosted glass, so the list shows through softly as it scrolls under it.
            .glass(RoundedRectangle(cornerRadius: 22, style: .continuous), interactive: true)
            // Liking the song: petals rain through the bar and a gold border draws round it.
            .overlay { BarCelebration(corner: 22) }
            .zoomSource(zoomID, in: zoom)
            .overlay(alignment: .bottom) {
                GeometryReader { g in
                    Capsule().fill(Theme.accent).frame(width: g.size.width * progress, height: 2)
                }
                .frame(height: 2)
                .padding(.horizontal, 12)
            }
            .padding(.horizontal, 8)
            .padding(.bottom, 4)
            .contentShape(Rectangle())
            .onTapGesture { showPlayer = true }
        }
    }

    /// Sideways: past 72 pt the song slides out, the next (or previous) one comes in from the
    /// other side, as on Android. Up: opens the player. Short drags spring back.
    private var swipeGesture: some Gesture {
        DragGesture(minimumDistance: 12)
            .onChanged { v in
                if abs(v.translation.width) > abs(v.translation.height) { swipe = v.translation.width }
            }
            .onEnded { v in
                let dx = v.translation.width, dy = v.translation.height
                if abs(dy) > abs(dx), dy < -40 { swipe = 0; showPlayer = true; return }
                guard abs(dx) >= swipeNeeded else {
                    withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) { swipe = 0 }
                    return
                }
                let dir: CGFloat = dx < 0 ? -1 : 1
                let width = UIScreen.main.bounds.width
                withAnimation(.easeIn(duration: 0.16)) { swipe = dir * width }
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.16) {
                    UIImpactFeedbackGenerator(style: .light).impactOccurred()
                    if dir < 0 { player.next() } else { player.previousSong() }
                    swipe = -dir * width * 0.5
                    withAnimation(.spring(response: 0.35, dampingFraction: 0.8)) { swipe = 0 }
                }
            }
    }

    private var progress: CGFloat {
        player.duration > 0 ? CGFloat(min(player.position / player.duration, 1)) : 0
    }
}

/// Full-screen player: artwork (or the song's video), lyrics, queue, and all the controls.
struct PlayerView: View {
    enum Pane { case art, lyrics, queue }

    @EnvironmentObject private var player: Player
    @EnvironmentObject private var session: Session
    @ObservedObject private var settings = Settings.shared
    @ObservedObject private var downloads = Downloads.shared
    @Environment(\.dismiss) private var dismiss
    @State private var scrubbing: Double?
    @State private var pane: Pane = .art
    @State private var video: URL?
    @State private var addToPlaylist = false
    @State private var shareStory = false
    @State private var showArtist = false
    /// Minimal front, as on Android: the steer buttons and quick actions show on request.
    @State private var showExtras = false
    @State private var bloomAt: CGPoint?
    @StateObject private var seekRipple = SeekRippleState()
    @State private var bloomStart: Date?

    var body: some View {
        NavigationStack {
            ZStack {
                Theme.background.ignoresSafeArea()
                if let t = player.current {
                    // In an overlay so the stretched cover can't make the screen wider than the phone
                    // (it pushed the title, shuffle, repeat, lyrics and queue buttons off the edges).
                    // Blurred once from a small copy (cached): a live blur of the full cover redrew
                    // the whole screen on every song change.
                    Color.clear
                        .overlay(CoverImage(url: t.imageUrl, px: 64, blurred: true, placeholder: false))
                        .clipped()
                        .opacity(0.7).ignoresSafeArea()
                    // Tinted glass: the blurred cover shows strongest at the top and deepens toward the
                    // buttons so they stay readable (Android does the same wash).
                    LinearGradient(colors: [.clear, Theme.background.opacity(0.55), Theme.background.opacity(0.9)],
                                   startPoint: .top, endPoint: .bottom).ignoresSafeArea()
                }
                if pane == .art, let video {
                    Color.clear.overlay(LoopingVideo(url: video)).clipped().ignoresSafeArea().opacity(0.9)
                    LinearGradient(colors: [.clear, .black.opacity(0.8)], startPoint: .center, endPoint: .bottom).ignoresSafeArea()
                }
                VStack(spacing: 18) {
                    switch pane {
                    case .art: nowPlaying
                    case .lyrics: LyricsPane()
                    case .queue: QueuePane()
                    }
                    titleRow
                    controls
                    // Small control rows stay at a size that fits the width; the song title and times
                    // still follow your text size. Hidden until "More" (the cover takes the room).
                    if showExtras {
                        Group {
                            steerRow.dynamicTypeSize(...DynamicTypeSize.large)
                            actionRow.dynamicTypeSize(...DynamicTypeSize.xLarge)
                        }
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                    bottomBar
                    // Where it's playing (tap for AirPlay and other speakers) and the maker's mark, as on Android.
                    HStack {
                        OutputLabel()
                        Spacer()
                        Signature(size: 12)
                    }
                    .padding(.horizontal, 26).padding(.top, -12)
                }
                .padding(.top, 8)
            }
            // Share (a story picture or video of the song, no link) on its own, just under the
            // three dots, in line with them: one tap instead of opening the menu.
            .overlay(alignment: .topTrailing) {
                if player.current != nil {
                    Button { shareStory = true } label: {
                        Image(systemName: "square.and.arrow.up").font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(Theme.text)
                            .frame(width: 36, height: 36)
                            .glass(Circle(), interactive: true)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Share")
                    .padding(.trailing, 10).padding(.top, 2)
                }
            }
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button { dismiss() } label: { Image(systemName: "chevron.down") }
                }
                ToolbarItem(placement: .navigationBarTrailing) { moreMenu }
            }
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(isPresented: $showArtist) {
                if let t = player.current { ArtistView(id: t.artistId, name: t.artists.components(separatedBy: ",").first ?? t.artists).withDestinations() }
            }
        }
        .sheet(isPresented: $addToPlaylist) { if let t = player.current { AddToPlaylistSheet(track: t) } }
        .sheet(isPresented: $shareStory) { if let t = player.current { StoryShareSheet(track: t) } }
        #if DEBUG
        .task { if UserDefaults.standard.bool(forKey: "openStory") { try? await Task.sleep(nanoseconds: 3_000_000_000); shareStory = true } }
        #endif
        .task(id: player.current?.id) { await loadVideo() }
        .onChange(of: settings.songVideos) { _ in Task { await loadVideo() } }
    }

    private func loadVideo() async {
        video = nil
        guard settings.songVideos, let t = player.current else { return }
        if let s = try? await AalapCore.shared.songVideo(track: t), let u = URL(string: s), player.current?.id == t.id {
            video = u
        }
    }

    @ViewBuilder private var nowPlaying: some View {
        // The cover takes the room left over by the controls, so with large text (or a small phone)
        // it shrinks instead of pushing into the top buttons and the lyrics/queue buttons off the bottom.
        GeometryReader { g in
            let side = max(120, min(g.size.width - 56, g.size.height - 8, 360))
            ZStack {
                Color.clear
                if let t = player.current, video == nil {
                    FullArtwork(url: t.imageUrl, size: side).shadow(radius: 20)
                }
                // The jump's ripple sits on the cover itself (over the video: the cover's place).
                SeekRipple(state: seekRipple)
                    .frame(width: side, height: side)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
            }
            .frame(width: g.size.width, height: g.size.height)
            // Double tap, as on Android (and YouTube): the left third goes back 10 s, the right
            // third forward 10 s (taps in a row add up), the middle likes with a heart bloom.
            // On the whole cover area, so it also works over a song's moving Canvas video.
            .contentShape(Rectangle())
            .gesture(SpatialTapGesture(count: 2).onEnded { e in
                guard player.current != nil else { return }
                doubleTap(e.location, width: g.size.width)
            })
            .overlay { HeartBloomLayer(at: bloomAt, start: bloomStart) }
        }
        .frame(maxHeight: .infinity)
    }

    private func doubleTap(_ e: CGPoint, width: CGFloat) {
        let third = width / 3
        if e.x < third || e.x > width - third {
            let forward = e.x > width - third
            player.skip(by: forward ? 10 : -10)
            seekRipple.tap(forward: forward)
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            return
        }
        bloomAt = e; bloomStart = Date()
        if !player.liked { player.toggleLike() }
    }

    private var titleRow: some View {
        HStack(alignment: .center) {
            VStack(alignment: .leading, spacing: 4) {
                Text(player.current?.title ?? "").font(.title2.bold()).lineLimit(1)
                Button {
                    if player.current?.artists.isEmpty == false { showArtist = true }
                } label: {
                    Text(player.current?.artists ?? "").font(.body).foregroundStyle(.secondary).lineLimit(1)
                }
                // Where it plays from, as on Android ("JioSaavn · 320 kbps", "YouTube · 130 kbps").
                if !player.sourceLabel.isEmpty {
                    Text(player.sourceLabel).font(.caption2.weight(.medium)).foregroundStyle(Theme.muted).lineLimit(1)
                }
            }
            Spacer()
            Button { player.toggleLike() } label: {
                LikeFillHeart(liked: player.liked, size: 24)
            }
            .accessibilityLabel(player.liked ? "Unlike" : "Like")
        }
        .padding(.horizontal, 28)
    }

    private var controls: some View {
        VStack(spacing: 16) {
            VStack(spacing: 4) {
                Slider(
                    value: Binding(get: { scrubbing ?? player.position }, set: { scrubbing = $0 }),
                    in: 0...max(player.duration, 1)
                ) { editing in
                    if !editing, let s = scrubbing { player.seek(to: s); scrubbing = nil }
                }
                HStack {
                    Text(formatTime(scrubbing ?? player.position))
                    Spacer()
                    Text(formatTime(player.duration))
                }
                .font(.caption).foregroundStyle(.secondary).monospacedDigit()
            }
            HStack {
                Button { player.toggleShuffle() } label: {
                    Image(systemName: "shuffle").font(.title3).foregroundStyle(player.shuffleOn ? Theme.accent : .secondary)
                }
                Spacer()
                Button { player.previous() } label: { Image(systemName: "backward.fill").font(.title) }
                Spacer()
                Button { player.toggle() } label: {
                    ZStack {
                        Circle().fill(Theme.accent).frame(width: 74, height: 74)
                        if player.isLoading {
                            ProgressView().tint(.black)
                        } else {
                            Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                                .font(.system(size: 30)).foregroundStyle(.black)
                        }
                    }
                }
                Spacer()
                Button { player.next() } label: { Image(systemName: "forward.fill").font(.title) }
                Spacer()
                Button { player.cycleRepeat() } label: {
                    Image(systemName: (player.repeatMode == .song || player.repeatMode == .songOnce) ? "repeat.1" : "repeat")
                        .font(.title3)
                        .foregroundStyle(player.repeatMode == .off ? .secondary : Theme.accent)
                        .overlay(alignment: .topTrailing) {
                            if player.repeatMode == .listOnce || player.repeatMode == .songOnce {
                                Text("1").font(.system(size: 9, weight: .heavy)).foregroundStyle(Theme.accent).offset(x: 5, y: -5)
                            }
                        }
                }
                .contextMenu {
                    Button("Loop queue once", systemImage: "repeat") { player.setRepeat(.listOnce) }
                    Button("Repeat this song once", systemImage: "repeat.1") { player.setRepeat(.songOnce) }
                    Button("Off", systemImage: "xmark") { player.setRepeat(.off) }
                }
            }
            .foregroundStyle(.primary)
        }
        .padding(.horizontal, 28)
    }

    /// Android's steer buttons: where the next songs go, in one tap (tap again to stop).
    private var steerRow: some View {
        // All four across the screen, each as wide as its words (Android's 12 pt text), so none is cut
        // off ("Something new" was, at the edge and then as "Something n…"); with very large text
        // they scroll instead.
        ViewThatFits(in: .horizontal) {
            steerButtons.padding(.horizontal, 16).frame(maxWidth: .infinity)
            ScrollView(.horizontal, showsIndicators: false) { steerButtons.padding(.horizontal, 16) }
        }
    }

    private var steerButtons: some View {
        HStack(spacing: 6) {
            ForEach(Array(["Calmer", "More energy", "Same vibe", "Something new"].enumerated()), id: \.offset) { i, label in
                let on = player.steer == i
                Button { player.steerTo(i) } label: {
                    Text(label).font(.caption.weight(on ? .bold : .medium))
                        .lineLimit(1).fixedSize()
                        .foregroundStyle(on ? Color.black : Color.white)
                        .padding(.horizontal, 11).padding(.vertical, 8)
                        .background(Capsule().fill(on ? Theme.accent : Color.white.opacity(0.08)))
                        .overlay(Capsule().stroke(on ? Theme.accent : Color.white.opacity(0.16)))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
    }

    /// Android's three buttons under the controls: add to a playlist, the artist, download.
    private var actionRow: some View {
        HStack(spacing: 8) {
            pill("Playlist", icon: "plus") { addToPlaylist = true }
            pill("Artist", icon: "person.fill") {
                if player.current?.artists.isEmpty == false { showArtist = true }
            }
            if let t = player.current {
                if downloads.isDownloaded(t.id) {
                    pill("Downloaded", icon: "checkmark.circle.fill", tint: Theme.accent) {}
                } else {
                    pill("Download", icon: "arrow.down.to.line") { downloads.download(t) }
                }
            }
        }
        .padding(.horizontal, 24)
    }

    private func pill(_ title: String, icon: String, tint: Color = .white, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            // "Downloaded" (and larger text sizes) shrink a little instead of ending in "…".
            HStack(spacing: 6) {
                Image(systemName: icon).font(.footnote.weight(.bold))
                Text(title).lineLimit(1).minimumScaleFactor(0.75)
            }
            .font(.subheadline.weight(.semibold)).foregroundStyle(tint)
            .padding(.horizontal, 8).frame(maxWidth: .infinity).padding(.vertical, 11)
                .background(Capsule().fill(Color.white.opacity(0.08)))
        }
        .buttonStyle(.plain)
    }

    private var bottomBar: some View {
        HStack {
            Button { withAnimation { pane = pane == .lyrics ? .art : .lyrics } } label: {
                Image(systemName: "quote.bubble").foregroundStyle(pane == .lyrics ? Theme.accent : .primary)
            }
            Spacer()
            if player.sleepAt != nil || player.sleepAtSongEnd {
                Label(player.sleepAtSongEnd ? "After this song" : (player.sleepAt.map { "Stops \($0.formatted(date: .omitted, time: .shortened))" } ?? ""), systemImage: "moon.zzz.fill")
                    .font(.caption).foregroundStyle(Theme.gold)
            }
            if player.speed != 1 {
                Text("\(player.speed, specifier: "%.2g")×").font(.caption.bold()).foregroundStyle(Theme.gold)
            }
            Spacer()
            Button { withAnimation(.spring(response: 0.4, dampingFraction: 0.85)) { showExtras.toggle() } } label: {
                Image(systemName: showExtras ? "chevron.down.circle.fill" : "ellipsis.circle").foregroundStyle(showExtras ? Theme.accent : .primary)
            }
            .accessibilityLabel(showExtras ? "Fewer controls" : "More controls")
            Spacer().frame(width: 18)
            Button { withAnimation { pane = pane == .queue ? .art : .queue } } label: {
                Image(systemName: "list.bullet").foregroundStyle(pane == .queue ? Theme.accent : .primary)
            }
        }
        .font(.title3)
        .padding(.horizontal, 32)
        .padding(.bottom, 10)
    }

    private var moreMenu: some View {
        Menu {
            if let t = player.current {
                Button { addToPlaylist = true } label: { Label("Add to playlist", systemImage: "plus.square.on.square") }
                if downloads.isDownloaded(t.id) {
                    Button(role: .destructive) { downloads.remove(t) } label: { Label("Remove download", systemImage: "trash") }
                } else {
                    Button { downloads.download(t) } label: { Label("Download", systemImage: "arrow.down.circle") }
                }
                if !t.artists.isEmpty {
                    Button { showArtist = true } label: { Label("Go to artist", systemImage: "person") }
                }
            }
            Menu {
                ForEach([15, 30, 45, 60, 90], id: \.self) { m in
                    Button("\(m) minutes") { player.sleep(minutes: m) }
                }
                Button("End of this song") { player.sleepAtEndOfSong() }
                if player.sleepAt != nil || player.sleepAtSongEnd {
                    Button("Turn off", role: .destructive) { player.cancelSleep() }
                }
            } label: { Label("Sleep timer", systemImage: "moon.zzz") }
            Menu {
                ForEach([0.5, 0.75, 1.0, 1.25, 1.5, 2.0] as [Float], id: \.self) { s in
                    Button { player.speed = s } label: {
                        if player.speed == s { Label("\(s, specifier: "%.2g")×", systemImage: "checkmark") } else { Text("\(s, specifier: "%.2g")×") }
                    }
                }
            } label: { Label("Speed", systemImage: "speedometer") }
            Toggle(isOn: $settings.songVideos) { Label("Song videos", systemImage: "film") }
        } label: {
            Image(systemName: "ellipsis.circle")
        }
    }
}

/// Lyrics that follow the song; tap a line to jump there.
struct LyricsPane: View {
    @EnvironmentObject private var player: Player
    @State private var lyrics: AalapLyrics?
    @State private var loading = true

    private var currentLine: Int? {
        guard let l = lyrics, l.synced else { return nil }
        let ms = Int64(player.position * 1000) + 300
        return l.lines.lastIndex { $0.startMs <= ms }
    }

    var body: some View {
        Group {
            if let l = lyrics {
                ScrollViewReader { proxy in
                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            ForEach(Array(l.lines.enumerated()), id: \.offset) { i, line in
                                Text(line.text.isEmpty ? "♪" : line.text)
                                    .font(.title3.bold())
                                    .foregroundStyle(i == currentLine ? Color.white : Color.white.opacity(l.synced ? 0.4 : 0.85))
                                    .id(i)
                                    .onTapGesture { if l.synced { player.seek(to: Double(line.startMs) / 1000) } }
                            }
                            Text("Lyrics: \(l.source)").font(.caption).foregroundStyle(.secondary).padding(.top, 20)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 28)
                        .padding(.vertical, 40)
                    }
                    .onChange(of: currentLine) { _, i in
                        if let i { withAnimation(.easeInOut) { proxy.scrollTo(i, anchor: .center) } }
                    }
                }
            } else if loading {
                ProgressView().frame(maxHeight: .infinity)
            } else {
                Text("No lyrics for this song").foregroundStyle(.secondary).frame(maxHeight: .infinity)
            }
        }
        .task(id: player.current?.id) {
            lyrics = nil
            loading = true
            if let t = player.current { lyrics = try? await AalapCore.shared.lyrics(track: t) }
            loading = false
        }
    }
}

/// Up next: tap to jump, drag to reorder, swipe to remove.
struct QueuePane: View {
    @EnvironmentObject private var player: Player

    var body: some View {
        List {
            Section("Up next") {
                let base = player.index + 1
                ForEach(Array(player.upcoming.enumerated()), id: \.offset) { i, t in
                    TrackRow(track: t)
                        .contentShape(Rectangle())
                        .onTapGesture { player.jump(to: base + i) }
                }
                .onDelete { idx in idx.sorted(by: >).forEach { player.removeFromQueue(at: base + $0) } }
                .onMove { from, to in
                    if let f = from.first { player.moveInQueue(from: base + f, to: base + (to > f ? to - 1 : to)) }
                }
                if player.upcoming.isEmpty {
                    Text("Songs like this one will play next").foregroundStyle(.secondary).listRowBackground(Color.clear)
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .environment(\.editMode, .constant(.active))
    }
}

/// The player's cover in full HD (1500 px on Spotify), as on Android. The 640 px copy shows first
/// and stays when a cover has no big copy, so the picture never blanks while the sharp one loads.
/// Lists keep their small covers: a 1500 px picture is ~430 KB.
struct FullArtwork: View {
    let url: String
    let size: CGFloat

    var body: some View {
        let hd = AalapCore.shared.coverHd(url: url)
        let full = AalapCore.shared.coverFull(url: url)
        ZStack {
            Artwork(url: hd, size: size)
            if full != hd {
                CoverImage(url: full, px: 1400, placeholder: false)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: 10))
    }
}

/// Spotify Canvas: a short muted video that loops behind the player (only while it's open).
struct LoopingVideo: UIViewRepresentable {
    let url: URL

    func makeUIView(context: Context) -> VideoView {
        let v = VideoView()
        v.play(url)
        return v
    }

    func updateUIView(_ v: VideoView, context: Context) { v.play(url) }

    static func dismantleUIView(_ v: VideoView, coordinator: ()) { v.stop() }

    final class VideoView: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        private var player: AVQueuePlayer?
        private var looper: AVPlayerLooper?
        private var current: URL?

        func play(_ url: URL) {
            guard url != current else { return }
            current = url
            let p = AVQueuePlayer()
            p.isMuted = true
            p.preventsDisplaySleepDuringVideoPlayback = false
            looper = AVPlayerLooper(player: p, templateItem: AVPlayerItem(url: url))
            (layer as! AVPlayerLayer).player = p
            (layer as! AVPlayerLayer).videoGravity = .resizeAspectFill
            player = p
            p.play()
        }

        func stop() {
            player?.pause()
            looper = nil
            player = nil
        }
    }
}


/// The system's output picker (AirPlay, Bluetooth speakers and headphones).
/// Android's device line: the speaker it's playing on ("This phone", the car, AirPods, a HomePod)
/// in saffron. Tapping opens iOS's AirPlay list. iOS says when the output changes; nothing polls.
struct OutputLabel: View {
    @State private var route = OutputLabel.current()

    var body: some View {
        HStack(spacing: 5) {
            Image(systemName: route.icon).font(.system(size: 13, weight: .semibold))
            Text(route.name).font(.system(size: 12, weight: .semibold)).lineLimit(1)
        }
        .foregroundStyle(Theme.accent)
        .padding(.vertical, 4).padding(.horizontal, 2)
        // The real AirPlay button sits over the label, invisible, so a tap opens the system list.
        .overlay(RoutePicker(hidden: true))
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Playing on \(route.name). Choose a speaker")
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification).receive(on: RunLoop.main)) { _ in
            route = OutputLabel.current()
        }
    }

    static func current() -> (name: String, icon: String) {
        guard let out = AVAudioSession.sharedInstance().currentRoute.outputs.first else { return ("This phone", "iphone") }
        switch out.portType {
        case .builtInSpeaker, .builtInReceiver: return ("This phone", "iphone")
        case .carAudio: return (out.portName, "car.fill")
        case .airPlay: return (out.portName, "airplayaudio")
        case .bluetoothA2DP, .bluetoothLE, .bluetoothHFP: return (out.portName, "headphones")
        case .headphones: return ("Headphones", "headphones")
        case .HDMI: return (out.portName, "tv")
        default: return (out.portName, "hifispeaker.fill")
        }
    }
}

struct RoutePicker: UIViewRepresentable {
    var hidden = false
    func makeUIView(context: Context) -> AVRoutePickerView {
        let v = AVRoutePickerView()
        v.tintColor = hidden ? .clear : .label
        v.activeTintColor = hidden ? .clear : UIColor(Theme.accent)
        v.prioritizesVideoDevices = false
        return v
    }
    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}
