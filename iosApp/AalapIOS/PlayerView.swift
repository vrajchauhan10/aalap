import SwiftUI
import AVKit
import AalapShared

/// The bar above the tabs: what's playing, play/pause, next. Tap to open the player.
struct MiniPlayer: View {
    @EnvironmentObject private var player: Player
    @Binding var showPlayer: Bool

    var body: some View {
        if let t = player.current {
            HStack(spacing: 12) {
                Artwork(url: t.imageUrl, size: 44)
                VStack(alignment: .leading, spacing: 2) {
                    Text(t.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Text(t.artists).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer()
                if player.isLoading {
                    ProgressView().frame(width: 36)
                } else {
                    Button { player.toggle() } label: {
                        Image(systemName: player.isPlaying ? "pause.fill" : "play.fill").font(.title2).frame(width: 36, height: 36)
                    }
                }
                Button { player.next() } label: {
                    Image(systemName: "forward.fill").font(.title3).frame(width: 36, height: 36)
                }
            }
            .foregroundStyle(.primary)
            .padding(.horizontal, 12).padding(.vertical, 8)
            .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 14))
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
    @State private var showArtist = false

    var body: some View {
        NavigationStack {
            ZStack {
                Theme.background.ignoresSafeArea()
                if let t = player.current {
                    AsyncImage(url: URL(string: t.imageUrl)) { $0.image?.resizable().scaledToFill() }
                        .blur(radius: 60).opacity(0.45).ignoresSafeArea()
                }
                if pane == .art, let video {
                    LoopingVideo(url: video).ignoresSafeArea().opacity(0.9)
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
                    bottomBar
                }
                .padding(.top, 8)
            }
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button { dismiss() } label: { Image(systemName: "chevron.down") }
                }
                ToolbarItem(placement: .navigationBarTrailing) { moreMenu }
            }
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(isPresented: $showArtist) {
                if let t = player.current { ArtistView(id: t.artistId, name: t.artists).withDestinations() }
            }
        }
        .sheet(isPresented: $addToPlaylist) { if let t = player.current { AddToPlaylistSheet(track: t) } }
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
        Spacer(minLength: 0)
        if let t = player.current, video == nil {
            Artwork(url: t.imageUrl, size: min(UIScreen.main.bounds.width - 56, 360))
                .shadow(radius: 20)
        }
        Spacer(minLength: 0)
    }

    private var titleRow: some View {
        HStack(alignment: .center) {
            VStack(alignment: .leading, spacing: 4) {
                Text(player.current?.title ?? "").font(.title2.bold()).lineLimit(1)
                Button {
                    if player.current?.artistId.isEmpty == false { showArtist = true }
                } label: {
                    Text(player.current?.artists ?? "").font(.body).foregroundStyle(.secondary).lineLimit(1)
                }
            }
            Spacer()
            if session.loggedIn {
                Button { player.toggleLike() } label: {
                    Image(systemName: player.liked ? "heart.fill" : "heart")
                        .font(.title2)
                        .foregroundStyle(player.liked ? Theme.accent : .primary)
                }
            }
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
            RoutePicker().frame(width: 28, height: 28)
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
                if session.loggedIn {
                    Button { addToPlaylist = true } label: { Label("Add to playlist", systemImage: "plus.square.on.square") }
                }
                if downloads.isDownloaded(t.id) {
                    Button(role: .destructive) { downloads.remove(t) } label: { Label("Remove download", systemImage: "trash") }
                } else {
                    Button { downloads.download(t) } label: { Label("Download", systemImage: "arrow.down.circle") }
                }
                if !t.artistId.isEmpty {
                    Button { showArtist = true } label: { Label("Go to artist", systemImage: "person") }
                }
                ShareLink(item: URL(string: "https://open.spotify.com/track/\(t.id)")!) { Label("Share", systemImage: "square.and.arrow.up") }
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
struct RoutePicker: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let v = AVRoutePickerView()
        v.tintColor = .label
        v.activeTintColor = UIColor(Theme.accent)
        return v
    }
    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}
