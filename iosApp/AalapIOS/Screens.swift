import SwiftUI
import UniformTypeIdentifiers
import AalapShared

// MARK: - Tabs

struct RootView: View {
    @EnvironmentObject private var player: Player
    @ObservedObject private var updater = Updater.shared
    @State private var showPlayer = false
    @State private var needLanguages = !AalapTaste.shared.languagesChosen()
    /// Which tab is showing, so the player zooms out of that tab's mini player.
    // Debug builds can start on another tab ("-startTab 1") for screen checks; the app always opens on Home.
    #if DEBUG
    @State private var tab = UserDefaults.standard.integer(forKey: "startTab")
    #else
    @State private var tab = 0
    #endif
    @Namespace private var playerZoom

    var body: some View {
        TabView(selection: $tab) {
            NavigationStack { HomeView().withDestinations() }
                .tint(Theme.accent)
                .withMiniPlayer($showPlayer, zoom: playerZoom, id: "mini0")
                .tabItem { Label("Home", systemImage: "house.fill") }
                .tag(0)
            NavigationStack { SearchView().withDestinations() }
                .tint(Theme.accent)
                .withMiniPlayer($showPlayer, zoom: playerZoom, id: "mini1")
                .tabItem { Label("Search", systemImage: "magnifyingglass") }
                .tag(1)
            NavigationStack { LibraryView().withDestinations() }
                .tint(Theme.accent)
                .withMiniPlayer($showPlayer, zoom: playerZoom, id: "mini2")
                .tabItem { Label("Library", systemImage: "music.note.list") }
                .tag(2)
        }
        // iOS 26's own tab bar is Liquid Glass: labels under the icons, and a glass drop you can
        // press and slide between tabs (it follows the finger, snaps with a spring, ticks), as
        // Android's. Only the chosen tab's colour is set here: the pages keep Aalap's saffron.
        .tint(Theme.tabOrange)
        // Full screen (a sheet left the page showing above it); it still grows out of the mini player.
        .fullScreenCover(isPresented: $showPlayer) { PlayerView().zoomTransition("mini\(tab)", in: playerZoom) }
        .onReceive(NotificationCenter.default.publisher(for: PlaybackCheck.openPlayer)) { _ in showPlayer = true }
        #if DEBUG
        // Screen checks: "-openStory 1" opens the player and its story share sheet.
        .task { if UserDefaults.standard.bool(forKey: "openStory") { try? await Task.sleep(nanoseconds: 2_500_000_000); showPlayer = true } }
        #endif
        // Marigold petals over everything when you like a song.
        .overlay { PetalShower() }
        .fullScreenCover(isPresented: $needLanguages) {
            NavigationStack { RecommendationSettingsView(onboarding: true) { needLanguages = false } }
        }
        .overlay(alignment: .top) { Toast() }
        .task { await updater.check() }
        .alert("Aalap \(updater.available?.version ?? "") is available",
               isPresented: Binding(get: { updater.available != nil && !updater.dismissed }, set: { if !$0 { updater.dismissed = true } })) {
            Button("Update") { if let u = updater.available { updater.install(u) } }
            Button("Later", role: .cancel) { updater.dismissed = true }
        } message: {
            Text(updater.available?.notes.prefix(300).description ?? "")
        }
    }
}

extension View {
    func withDestinations() -> some View {
        navigationDestination(for: AalapCollection.self) { c in
            if c.kind == "artist" { ArtistView(id: c.id, name: c.title) } else { CollectionView(collection: c) }
        }
    }

    fileprivate func withMiniPlayer(_ show: Binding<Bool>, zoom: Namespace.ID, id: String) -> some View {
        modifier(MiniPlayerRoom(show: show, zoom: zoom, zoomID: id))
    }

    /// The view the player zooms out of (iOS 18+; before it, the sheet slides up as usual).
    @ViewBuilder func zoomSource(_ id: String, in ns: Namespace.ID?) -> some View {
        if #available(iOS 18.0, *), let ns { matchedTransitionSource(id: id, in: ns) } else { self }
    }

    /// The player's side of that zoom.
    @ViewBuilder func zoomTransition(_ id: String, in ns: Namespace.ID) -> some View {
        if #available(iOS 18.0, *) { navigationTransition(.zoom(sourceID: id, in: ns)) } else { self }
    }

    /// Long-press menu for a song: play next, queue, like, add to playlist, download, artist.
    func trackMenu(_ t: AalapTrack) -> some View {
        modifier(TrackMenu(track: t))
    }
}

/// The mini player above the tab bar, and room for it under every scrolling screen: the inset alone
/// moved the mini player up but not the end of the lists, so the last row (the mood tiles on Search,
/// the last shelf on Home) stayed hidden behind it and couldn't be scrolled into view.
private struct MiniPlayerRoom: ViewModifier {
    let show: Binding<Bool>
    let zoom: Namespace.ID
    let zoomID: String
    @EnvironmentObject private var player: Player

    func body(content: Content) -> some View {
        let room: CGFloat = player.current == nil ? 0 : 84
        if #available(iOS 17.0, *) {
            content
                .contentMargins(.bottom, room, for: .scrollContent)
                .safeAreaInset(edge: .bottom) { MiniPlayer(showPlayer: show, zoom: zoom, zoomID: zoomID) }
        } else {
            content.safeAreaInset(edge: .bottom) { MiniPlayer(showPlayer: show, zoom: zoom, zoomID: zoomID) }
        }
    }
}

struct TrackMenu: ViewModifier {
    let track: AalapTrack
    @EnvironmentObject private var player: Player
    @EnvironmentObject private var session: Session
    @ObservedObject private var library = LibraryStore.shared
    @ObservedObject private var downloads = Downloads.shared
    @State private var addToPlaylist = false
    @State private var shareStory = false

    func body(content: Content) -> some View {
        content
            .contextMenu {
                Button { player.playNext(track) } label: { Label("Play next", systemImage: "text.insert") }
                Button { player.addToQueue(track) } label: { Label("Add to queue", systemImage: "text.append") }
                Button { player.startRadio(track) } label: { Label("Start radio", systemImage: "dot.radiowaves.left.and.right") }
                // Likes and Aalap playlists work without an account, as on Android.
                let liked = library.isLiked(track.id)
                Button { library.toggleLike(track) } label: { Label(liked ? "Remove from Liked" : "Like", systemImage: liked ? "heart.slash" : "heart") }
                Button { addToPlaylist = true } label: { Label("Add to playlist", systemImage: "plus.square.on.square") }
                if downloads.isDownloaded(track.id) {
                    Button(role: .destructive) { downloads.remove(track) } label: { Label("Remove download", systemImage: "trash") }
                } else {
                    Button { downloads.download(track) } label: { Label("Download", systemImage: "arrow.down.circle") }
                }
                if !track.artists.isEmpty {
                    // An empty id is looked up by name on the artist page.
                    NavigationLink(value: AalapCollection(id: track.artistId, kind: "artist", title: track.artists.components(separatedBy: ",").first ?? "", subtitle: "Artist", imageUrl: "")) {
                        Label("Go to artist", systemImage: "person")
                    }
                }
                Menu {
                    Button { player.feedback(track, kind: "more") } label: { Label("More like this", systemImage: "hand.thumbsup") }
                    Button { player.feedback(track, kind: "less") } label: { Label("Less like this", systemImage: "hand.thumbsdown") }
                    Button(role: .destructive) { player.feedback(track, kind: "song") } label: { Label("Don't play this song", systemImage: "nosign") }
                    Button(role: .destructive) { player.feedback(track, kind: "artist") } label: { Label("Don't play this artist", systemImage: "person.crop.circle.badge.xmark") }
                } label: { Label("Recommendations", systemImage: "wand.and.stars") }
                // A picture or video of the song for a story, as on Android (no link).
                Button { shareStory = true } label: { Label("Share", systemImage: "square.and.arrow.up") }
            }
            .sheet(isPresented: $addToPlaylist) { AddToPlaylistSheet(track: track) }
            .sheet(isPresented: $shareStory) { StoryShareSheet(track: track) }
    }
}

/// Short messages ("isn't available yet — skipping", "Added to Liked Songs"), gone after 3 s.
struct Toast: View {
    @ObservedObject private var toaster = Toaster.shared

    var body: some View {
        if let m = toaster.message {
            Text(m)
                .font(.footnote.weight(.semibold))
                .padding(.horizontal, 14).padding(.vertical, 8)
                .background(.ultraThinMaterial, in: Capsule())
                .padding(.top, 6)
                .transition(.move(edge: .top).combined(with: .opacity))
                .task(id: m) {
                    try? await Task.sleep(nanoseconds: 3_000_000_000)
                    withAnimation { toaster.message = nil }
                }
        }
    }
}

// MARK: - Home

struct HomeView: View {
    @EnvironmentObject private var session: Session
    @EnvironmentObject private var player: Player
    @ObservedObject private var history = History.shared
    // Last time's rows and mixes show at once; fresh ones replace them when they arrive.
    @State private var sections: [AalapSection] = AalapCore.shared.homeCached()
    @State private var mixes: [AalapMix] = MixStore.shared.kept
    @State private var loading = true
    @ObservedObject private var settings = Settings.shared
    /// "More for you" tapped: the rest of Home shows until the app closes.
    @State private var showAllHome = false
    @State private var showToday = false
    @ObservedObject private var today = TodayStore.shared

    @State private var editHome = false
    @ObservedObject private var network = Connectivity.shared

    /// One Home section in the order chosen in Edit Home; "More to explore" is Home's own rows.
    enum HomeRow: Identifiable {
        case recent, mixes, feed(Int, AalapSection)
        var id: String {
            switch self { case .recent: return "recent"; case .mixes: return "mixes"; case .feed(let i, _): return "feed\(i)" }
        }
    }

    private var allRows: [HomeRow] {
        settings.homeOrder.filter { !settings.homeHidden.contains($0) }.flatMap { key -> [HomeRow] in
            switch key {
            case "recent": return history.tracks.isEmpty ? [] : [.recent]
            case "mixes": return mixes.isEmpty ? [] : [.mixes]
            case "more": return sections.enumerated().map { .feed($0.offset, $0.element) }
            default: return []
            }
        }
    }

    /// Minimal Home, as on Android: three sections up front, the rest under "More for you".
    private var shownRows: [HomeRow] {
        guard settings.minimalHome, !showAllHome else { return allRows }
        return Array(allRows.prefix(3))
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 26) {
                header
                // Android's strip: no internet, so what you can play is your downloads.
                if !network.online { OfflineNote(text: "No internet — your downloads still play") }
                if !session.loggedIn { LoginPrompt() }
                if let last = history.tracks.first { continueCard(last) }
                // Aaj ka Aalap always comes first among the sections, as on Android (not counted
                // in Minimal Home's three).
                TodayCard {
                    if today.tracks.isEmpty { showToday = true } else { player.play(today.tracks, startAt: 0) }
                }
                .padding(.horizontal)
                .contentShape(Rectangle())
                .onTapGesture { showToday = true }
                ForEach(shownRows) { row in
                    switch row {
                    case .recent:
                        VStack(alignment: .leading, spacing: 10) {
                            Text("Recently played").font(.title3.bold()).padding(.horizontal)
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(alignment: .top, spacing: 14) {
                                    ForEach(Array(history.tracks.prefix(15).enumerated()), id: \.offset) { i, t in
                                        TrackCard(t: t)
                                            .onTapGesture { player.play(Array(history.tracks.prefix(15)), startAt: i) }
                                            .trackMenu(t)
                                    }
                                }
                                .padding(.horizontal)
                            }
                        }
                    case .mixes:
                        VStack(alignment: .leading, spacing: 10) {
                            Text("Made for you").font(.title3.bold()).padding(.horizontal)
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(alignment: .top, spacing: 14) {
                                    ForEach(mixes, id: \.id) { m in
                                        NavigationLink { MixView(mix: m) } label: { MixCard(mix: m) }.buttonStyle(.plain)
                                    }
                                }
                                .padding(.horizontal)
                            }
                        }
                    case .feed(_, let s):
                        VStack(alignment: .leading, spacing: 10) {
                            Text(s.title).font(.title3.bold()).padding(.horizontal)
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(alignment: .top, spacing: 14) {
                                    ForEach(Array(s.items.enumerated()), id: \.offset) { _, c in
                                        NavigationLink(value: c) { CollectionCard(c: c) }.buttonStyle(.plain)
                                    }
                                }
                                .padding(.horizontal)
                            }
                        }
                    }
                }
                if shownRows.count < allRows.count {
                    Button { withAnimation(.spring(response: 0.45, dampingFraction: 0.85)) { showAllHome = true } } label: {
                        HStack(spacing: 8) {
                            Text("More for you").font(.subheadline.weight(.semibold)).foregroundStyle(Theme.text)
                            Image(systemName: "chevron.down").font(.caption.bold()).foregroundStyle(Theme.accent)
                        }
                        .padding(.horizontal, 22).padding(.vertical, 12)
                        .glass(Capsule(), interactive: true)
                    }
                    .buttonStyle(.plain)
                    .frame(maxWidth: .infinity)
                }
                if loading && sections.isEmpty {
                    ProgressView().frame(maxWidth: .infinity).padding(.top, 60)
                } else if sections.isEmpty && session.loggedIn {
                    EmptyState(text: "Couldn't load Home. Pull down to try again.")
                }
                Button("Edit Home") { editHome = true }
                    .font(.subheadline).foregroundStyle(Theme.muted)
                    .frame(maxWidth: .infinity).padding(.top, 8)
                // The maker's mark, bottom-right, as on Android.
                Signature().frame(maxWidth: .infinity, alignment: .trailing).padding(.trailing, 26)
            }
            .padding(.vertical)
        }
        .background(Backdrop())
        .toolbar(.hidden, for: .navigationBar)
        .refreshable { await load(); mixes = await MixStore.shared.mixes(recent: history.tracks, force: true) }
        .task(id: session.loggedIn) { await load() }
        .task { mixes = await MixStore.shared.mixes(recent: history.tracks) }
        .task { await today.load() }
        .navigationDestination(isPresented: $showToday) { TodayView() }
        .sheet(isPresented: $editHome) { EditHomeView() }
    }

    /// Android's Home top: the greeting, your name with the app version, and your profile (settings).
    private var header: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(alignment: .center) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(greeting).font(.callout).foregroundStyle(Theme.muted)
                    HStack(spacing: 8) {
                        Text(session.displayName ?? "Aalap").font(.system(size: 32, weight: .bold)).foregroundStyle(Theme.text).lineLimit(1)
                        Text("v\(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "")")
                            .font(.caption.weight(.semibold)).foregroundStyle(Theme.accent)
                            .padding(.horizontal, 7).padding(.vertical, 3)
                            .background(Capsule().fill(Theme.surfaceHigh))
                    }
                }
                Spacer()
                NavigationLink { SettingsView() } label: {
                    Image(systemName: "person.crop.circle.fill").font(.system(size: 30)).foregroundStyle(Theme.accent)
                        .frame(width: 48, height: 48).glass(Circle(), interactive: true)
                }
                .accessibilityLabel("Profile")
            }
            // Four equal tiles across the screen: in a scrolling row "Wrapped" sat off the edge.
            HStack(spacing: 8) {
                NavigationLink { LikedView() } label: { QuickChip(icon: "heart.fill", title: "Liked") }
                NavigationLink { TrackListView(title: "Downloads", tracks: Downloads.shared.tracks, emptyText: "Long-press a song (or use Download on a playlist) to keep it on your phone.") } label: {
                    QuickChip(icon: "arrow.down.circle.fill", title: "Downloads")
                }
                NavigationLink { TrackListView(title: "Recently played", tracks: history.tracks, emptyText: "Songs you play show up here.") } label: {
                    QuickChip(icon: "clock.fill", title: "History")
                }
                NavigationLink { WrappedView() } label: { QuickChip(icon: "sparkles", title: "Wrapped") }
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal)
    }

    /// The last song you played, one tap to carry on (Android's Continue listening).
    private func continueCard(_ t: AalapTrack) -> some View {
        HStack(spacing: 14) {
            Artwork(url: t.imageUrl, size: 64)
            VStack(alignment: .leading, spacing: 4) {
                Text("CONTINUE LISTENING").font(.caption.weight(.bold)).tracking(1.2).foregroundStyle(Theme.accent)
                Text(t.title).font(.headline).foregroundStyle(Theme.text).lineLimit(1)
                Text(t.artists).font(.subheadline).foregroundStyle(Theme.muted).lineLimit(1)
            }
            Spacer(minLength: 0)
            Image(systemName: "play.fill").font(.title2).foregroundStyle(Theme.accent)
        }
        .padding(14)
        .glass(RoundedRectangle(cornerRadius: 20, style: .continuous), interactive: true)
        .padding(.horizontal)
        .contentShape(Rectangle())
        .onTapGesture { player.play(history.tracks, startAt: 0) }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }

    private var greeting: String {
        let h = Calendar.current.component(.hour, from: Date())
        return h < 12 ? "Good morning" : h < 17 ? "Good afternoon" : "Good evening"
    }

    private func load() async {
        loading = true
        if session.loggedIn {
            // A failed or empty answer keeps what's showing instead of blanking Home.
            if let fresh = try? await AalapCore.shared.home(), !fresh.isEmpty { sections = fresh }
        } else {
            // Without an account: popular playlists as Home rows.
            var out: [AalapSection] = []
            for (title, q) in [("Bollywood hits", "Bollywood hits"), ("Punjabi", "Punjabi hits"), ("Top songs", "Top 50"), ("Devotional", "Bhakti")] {
                if let r = try? await AalapCore.shared.search(query: q), !r.collections.isEmpty {
                    out.append(AalapSection(title: title, items: r.collections.filter { $0.kind != "artist" }))
                }
            }
            sections = out
        }
        loading = false
    }
}

/// A rounded button with an icon, as in Android's Home row (Liked, Downloads, History).
struct QuickChip: View {
    let icon: String
    let title: String

    var body: some View {
        VStack(spacing: 6) {
            Image(systemName: icon).font(.title3).foregroundStyle(Theme.accent).frame(height: 24)
            Text(title).font(.caption.weight(.semibold)).foregroundStyle(Theme.text)
                .lineLimit(1).minimumScaleFactor(0.75)
        }
        .padding(.horizontal, 4).padding(.vertical, 12)
        .frame(maxWidth: .infinity)
        .glass(RoundedRectangle(cornerRadius: 16, style: .continuous), interactive: true)
        .contentShape(RoundedRectangle(cornerRadius: 16))
    }
}

struct LoginPrompt: View {
    /// False inside a Settings row, which already draws the box (it showed a box inside a box).
    var boxed = true
    @EnvironmentObject private var session: Session
    @State private var showLogin = false

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text("Log in for your music").font(.headline)
                Text("Your Home, Liked Songs and playlists").font(.footnote).foregroundStyle(.secondary)
            }
            .layoutPriority(1)
            Spacer(minLength: 10)
            Button { showLogin = true } label: {
                Text("Log in").font(.subheadline.weight(.bold)).foregroundStyle(.black)
                    .lineLimit(1).fixedSize()
                    .padding(.horizontal, 18).padding(.vertical, 9)
                    .background(Capsule().fill(Theme.accent))
            }
            .buttonStyle(.plain)
        }
        .padding(boxed ? 16 : 0)
        .modifier(BoxedGlass(boxed: boxed))
        .padding(.horizontal, boxed ? 16 : 0)
        .sheet(isPresented: $showLogin) {
            SpotifyLoginSheet { cookie in
                showLogin = false
                session.logIn(cookie: cookie)
            }
        }
    }
}

struct CollectionCard: View {
    let c: AalapCollection

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Artwork(url: c.imageUrl, size: 150, round: c.kind == "artist")
            Text(c.title).font(.subheadline.weight(.semibold)).lineLimit(2)
            Text(c.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
        .frame(width: 150, alignment: .leading)
    }
}

struct MixCard: View {
    let mix: AalapMix

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            ZStack {
                RoundedRectangle(cornerRadius: 10).fill(Theme.accent.opacity(0.25))
                let c = mix.covers
                if c.count >= 4 {
                    VStack(spacing: 0) {
                        HStack(spacing: 0) { Artwork(url: c[0], size: 75, round: false); Artwork(url: c[1], size: 75, round: false) }
                        HStack(spacing: 0) { Artwork(url: c[2], size: 75, round: false); Artwork(url: c[3], size: 75, round: false) }
                    }.clipShape(RoundedRectangle(cornerRadius: 10))
                } else if let f = c.first {
                    Artwork(url: f, size: 150)
                }
            }
            .frame(width: 150, height: 150)
            Text(mix.title).font(.subheadline.weight(.semibold)).lineLimit(2)
            Text(mix.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
        .frame(width: 150, alignment: .leading)
    }
}

/// A "Made for you" list: play it, shuffle it, or pick a song.
struct MixView: View {
    let mix: AalapMix
    @EnvironmentObject private var player: Player
    @ObservedObject private var downloads = Downloads.shared

    var body: some View {
        List {
            VStack(spacing: 10) {
                Text(mix.title).font(.title2.bold()).multilineTextAlignment(.center)
                Text("\(mix.subtitle) · \(mix.tracks.count) songs").font(.subheadline).foregroundStyle(.secondary)
                HStack(spacing: 14) {
                    Button { player.play(mix.tracks) } label: { Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity) }.buttonStyle(AalapButtonStyle(prominent: true))
                    Button { player.play(mix.tracks, startAt: 0, shuffle: true) } label: { Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity) }.buttonStyle(AalapButtonStyle())
                    Button { downloads.download(mix.tracks); Toaster.shared.show("Downloading \(mix.tracks.count) songs") } label: { Image(systemName: "arrow.down.circle") }.buttonStyle(AalapButtonStyle())
                }
            }
            .frame(maxWidth: .infinity)
            .listRowBackground(Color.clear).listRowSeparator(.hidden)
            ForEach(Array(mix.tracks.enumerated()), id: \.offset) { i, t in
                TrackRow(track: t, playing: player.current?.id == t.id, downloaded: downloads.isDownloaded(t.id))
                    .contentShape(Rectangle())
                    .onTapGesture { player.play(mix.tracks, startAt: i) }
                    .trackMenu(t)
            }
        }
        .listStyle(.plain).scrollContentBackground(.hidden).background(Backdrop())
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct TrackCard: View {
    let t: AalapTrack

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Artwork(url: t.imageUrl, size: 130)
            Text(t.title).font(.subheadline.weight(.semibold)).lineLimit(1)
            Text(t.artists).font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
        .frame(width: 130, alignment: .leading)
        .contentShape(Rectangle())
    }
}

// MARK: - Search

struct SearchView: View {
    @State private var query = ""
    @State private var result: AalapSearch?
    @State private var searching = false
    @State private var filter = "All"
    @State private var showAllPlayed = false
    @FocusState private var focused: Bool
    @EnvironmentObject private var player: Player
    /// The songs you listened to last: one tap plays one again instead of typing its name out.
    @ObservedObject private var history = History.shared

    private let quick = ["Arijit Singh", "Punjabi hits", "Lofi", "Hanuman Chalisa", "Garba", "Top 50 India", "Old is gold"]

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0, pinnedViews: [.sectionHeaders]) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Search").font(.system(size: 34, weight: .bold)).foregroundStyle(Theme.text)
                    Text("Any song, artist, album, playlist or mood").font(.subheadline).foregroundStyle(Theme.muted)
                }
                .padding(.horizontal, 16).padding(.top, 8).padding(.bottom, 6)
                Section {
                    if query.trimmingCharacters(in: .whitespaces).isEmpty { explore } else { results }
                } header: {
                    VStack(spacing: 0) {
                        searchBar
                        if !query.isEmpty && result != nil { filterChips }
                    }
                    .background(PinnedBackdrop())
                }
            }
            .padding(.bottom, 24)
        }
        .scrollDismissesKeyboard(.immediately)
        .background(Backdrop())
        .toolbar(.hidden, for: .navigationBar)
        .task(id: query) {
            // Waits for a pause in typing before asking.
            let q = query.trimmingCharacters(in: .whitespaces)
            guard !q.isEmpty else { result = nil; return }
            try? await Task.sleep(nanoseconds: 400_000_000)
            guard !Task.isCancelled else { return }
            searching = true
            let r = try? await AalapCore.shared.search(query: q)
            guard !Task.isCancelled else { return }
            result = r
            filter = "All"
            searching = false
        }
    }

    /// A slim rounded box with a saffron outline while typing, like Android's.
    private var searchBar: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass").font(.system(size: 17, weight: .medium))
                .foregroundStyle(focused ? Theme.accent : Theme.muted)
            TextField("", text: $query, prompt: Text("Songs, artists or playlists").font(.system(size: 15)).foregroundColor(Theme.muted))
                .font(.system(size: 16, weight: .medium))
                .tint(Theme.accent)
                .focused($focused)
                .submitLabel(.search)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .foregroundStyle(Theme.text)
            if !query.isEmpty {
                Button { query = "" } label: {
                    Image(systemName: "xmark").font(.caption.bold()).foregroundStyle(Theme.text)
                        .frame(width: 24, height: 24).background(Circle().fill(Theme.surfaceHigh))
                }
                .accessibilityLabel("Clear")
            }
        }
        .padding(.horizontal, 16).frame(height: 46)
        .contentShape(Capsule())
        .onTapGesture { focused = true }
        .glass(Capsule())
        // A thin line round it always (as Android), saffron while typing.
        .overlay(Capsule().strokeBorder(focused ? Theme.accent : Theme.hairline, lineWidth: focused ? 1.5 : 1))
        .animation(.easeOut(duration: 0.2), value: focused)
        .padding(.horizontal, 16).padding(.vertical, 8)
    }

    // MARK: Before typing

    @ViewBuilder private var explore: some View {
        let played = history.tracks
        if !played.isEmpty {
            HStack {
                Text("Recently played").font(.title3.bold()).foregroundStyle(Theme.text)
                Spacer()
                if played.count > 4 {
                    Button(showAllPlayed ? "Show less" : "See all") { withAnimation { showAllPlayed.toggle() } }
                        .font(.footnote.weight(.semibold)).foregroundStyle(Theme.muted)
                }
            }
            .padding(.horizontal, 16).padding(.top, 14).padding(.bottom, 4)
            let shown = Array(played.prefix(showAllPlayed ? 30 : 4))
            // Each row is known by its song (not its position), so a list that changes never shows old rows.
            ForEach(Array(shown.enumerated()), id: \.element.id) { _, t in
                SongResultRow(track: t, playing: player.current?.id == t.id,
                              onRemove: { withAnimation(.easeOut(duration: 0.2)) { history.remove(t) } })
                    .onTapGesture { focused = false; player.startRadio(t, announce: false) }
                    .trackMenu(t)
            }
        }
        Text("Quick searches").font(.title3.bold()).foregroundStyle(Theme.text)
            .padding(.horizontal, 16).padding(.top, 22).padding(.bottom, 10)
        FlowChips(items: quick) { query = $0 }
            .padding(.horizontal, 16)
        Text("Moods").font(.title3.bold()).foregroundStyle(Theme.text)
            .padding(.horizontal, 16).padding(.top, 22).padding(.bottom, 10)
        // Android's mood tiles: each with its hand-drawn craft motif (CraftArt.swift), no plain boxes.
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 10) {
                ForEach(MoodTile.all) { m in
                    Button { query = m.query } label: {
                        CraftTile(tile: m)
                            .frame(width: 120, height: 72)
                            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
        }
        Text("Explore").font(.title3.bold()).foregroundStyle(Theme.text)
            .padding(.horizontal, 16).padding(.top, 22).padding(.bottom, 10)
        LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible(), spacing: 10)], spacing: 10) {
            ForEach(MoodTile.explore) { t in
                Button { query = t.query } label: {
                    CraftTile(tile: t, titleSize: 16)
                        .frame(height: 92)
                        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 16)
    }

    // MARK: Results

    private var filterChips: some View {
        let r = result
        var options = ["All"]
        if !(r?.tracks.isEmpty ?? true) { options.append("Songs") }
        for (name, kind) in [("Artists", "artist"), ("Albums", "album"), ("Playlists", "playlist")]
            where r?.collections.contains(where: { $0.kind == kind }) ?? false { options.append(name) }
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(options, id: \.self) { o in
                    Button(o) { filter = o }
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(filter == o ? Color.white : Theme.text)
                        .padding(.horizontal, 16).padding(.vertical, 7)
                        .background(Capsule().fill(filter == o ? Theme.accent : Color.clear))
                        .glass(Capsule(), interactive: true)
                }
            }
            .padding(.horizontal, 16).padding(.bottom, 8)
        }
    }

    @ViewBuilder private var results: some View {
        if let r = result {
            let tracks = r.tracks
            let kinds: [String: String] = ["Artists": "artist", "Albums": "album", "Playlists": "playlist"]
            let cols = r.collections.filter { c in filter == "All" || kinds[filter] == c.kind }
            if (filter == "All" || filter == "Songs"), let top = tracks.first {
                // As on Android: the song you tapped, then songs like it in your languages (not the rest of the results).
                TopResultCard(track: top) { focused = false; player.startRadio(top, announce: false) }
                    .trackMenu(top)
            }
            if filter == "All" || filter == "Songs" {
                let rest = Array(tracks.dropFirst().prefix(filter == "Songs" ? 50 : 6))
                ForEach(rest, id: \.id) { t in
                    SongResultRow(track: t, playing: player.current?.id == t.id)
                        .onTapGesture { focused = false; player.startRadio(t, announce: false) }
                        .trackMenu(t)
                }
            }
            if filter != "Songs" {
                ForEach(cols, id: \.self) { c in
                    NavigationLink(value: c) { CollectionRow(c: c).padding(.horizontal, 16).padding(.vertical, 6) }
                        .buttonStyle(.plain)
                }
            }
            if tracks.isEmpty && r.collections.isEmpty && !searching {
                Text("No results. Try another word.").foregroundStyle(Theme.muted).padding(16)
            }
        } else if searching {
            ProgressView().tint(Theme.accent).frame(maxWidth: .infinity).padding(.top, 40)
        }
    }
}

/// A song in Search, as on Android: cover, title, "Song • artists".
struct SongResultRow: View {
    let track: AalapTrack
    var playing = false
    /// Shown as a ✕ at the end (Recently played): takes the row off that list.
    var onRemove: (() -> Void)? = nil

    var body: some View {
        HStack(spacing: 12) {
            Artwork(url: track.imageUrl, size: 52)
            VStack(alignment: .leading, spacing: 4) {
                Text(track.title).font(.body.weight(.medium)).foregroundStyle(playing ? Theme.accent : Theme.text).lineLimit(1)
                Text("Song • \(track.artists)").font(.subheadline).foregroundStyle(Theme.muted).lineLimit(1)
            }
            Spacer(minLength: 0)
            if let onRemove {
                Button(action: onRemove) {
                    Image(systemName: "xmark").font(.footnote.weight(.semibold)).foregroundStyle(Theme.muted)
                        .frame(width: 36, height: 36).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Remove from Recently played")
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 7)
        .contentShape(Rectangle())
    }
}

/// The song you most likely meant, big and on top, with a Play button (Android's top result).
struct TopResultCard: View {
    let track: AalapTrack
    let onPlay: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("TOP RESULT").font(.caption.weight(.bold)).tracking(1.2).foregroundStyle(Theme.accent)
            HStack(spacing: 14) {
                Artwork(url: track.imageUrl, size: 76)
                VStack(alignment: .leading, spacing: 4) {
                    Text(track.title).font(.title3.bold()).foregroundStyle(Theme.text).lineLimit(2)
                    Text("Song • \(track.artists)").font(.subheadline).foregroundStyle(Theme.muted).lineLimit(1)
                }
                Spacer(minLength: 0)
                Button(action: onPlay) {
                    Label("Play", systemImage: "play.fill").font(.subheadline.bold()).foregroundStyle(.white)
                        .padding(.horizontal, 14).padding(.vertical, 9).background(Capsule().fill(Theme.accent))
                }
            }
        }
        .padding(14)
        .glass(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 18).stroke(Theme.hairline))
        .padding(.horizontal, 16).padding(.vertical, 8)
        .contentShape(Rectangle())
        .onTapGesture(perform: onPlay)
    }
}

/// Rounded chips that wrap onto new lines.
struct FlowChips: View {
    let items: [String]
    let onTap: (String) -> Void

    var body: some View {
        WrapLayout(spacing: 8) {
            ForEach(items, id: \.self) { q in
                Button { onTap(q) } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "arrow.up.right").font(.caption.bold()).foregroundStyle(Theme.accent)
                        Text(q).font(.subheadline).foregroundStyle(Theme.text).lineLimit(1)
                    }
                    .padding(.horizontal, 14).padding(.vertical, 9)
                    .glass(Capsule(), interactive: true)
                }
                .buttonStyle(.plain)
            }
        }
    }
}

/// Lays children left to right and starts a new line when one doesn't fit.
struct WrapLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? 360
        var x: CGFloat = 0, y: CGFloat = 0, line: CGFloat = 0
        for s in subviews {
            let z = s.sizeThatFits(.unspecified)
            if x > 0 && x + z.width > width { x = 0; y += line + spacing; line = 0 }
            x += z.width + spacing; line = max(line, z.height)
        }
        return CGSize(width: width, height: y + line)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, line: CGFloat = 0
        for s in subviews {
            let z = s.sizeThatFits(.unspecified)
            if x > bounds.minX && x + z.width > bounds.maxX { x = bounds.minX; y += line + spacing; line = 0 }
            s.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(z))
            x += z.width + spacing; line = max(line, z.height)
        }
    }
}

// MARK: - Library

struct LibraryView: View {
    @EnvironmentObject private var session: Session
    @ObservedObject private var downloads = Downloads.shared
    @ObservedObject private var history = History.shared
    @ObservedObject private var library = LibraryStore.shared
    @State private var items: [AalapCollection] = []
    @State private var loading = true
    @State private var filter = "All"
    @State private var newPlaylist = false
    @State private var newName = ""

    private var shown: [AalapCollection] {
        switch filter {
        case "Playlists": return items.filter { $0.kind == "playlist" || $0.kind == "liked" }
        case "Albums": return items.filter { $0.kind == "album" }
        case "Artists": return items.filter { $0.kind == "artist" }
        default: return items
        }
    }

    var body: some View {
        List {
            if !session.loggedIn {
                LoginPrompt().listRowBackground(Color.clear).listRowInsets(EdgeInsets()).listRowSeparator(.hidden)
            }
            Picker("Show", selection: $filter) {
                ForEach(["All", "Playlists", "Albums", "Artists"], id: \.self) { Text($0) }
            }
            .pickerStyle(.segmented)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)

            // Liked songs and Aalap playlists need no account (as on Android).
            if filter == "All" || filter == "Playlists" {
                NavigationLink { LikedView() } label: {
                    LibraryShortcut(icon: "heart.fill", title: "Liked songs", subtitle: "\(library.likes.count) \(library.likes.count == 1 ? "song" : "songs")")
                }
                .listRowBackground(Color.clear)
            }
            NavigationLink { TrackListView(title: "Downloads", tracks: downloads.tracks, emptyText: "Long-press a song (or use Download on a playlist) to keep it on your phone.") } label: {
                LibraryShortcut(icon: "arrow.down.circle.fill", title: "Downloads", subtitle: "\(downloads.tracks.count) songs · plays offline")
            }
            .listRowBackground(Color.clear)
            NavigationLink { TrackListView(title: "Recently played", tracks: history.tracks, emptyText: "Songs you play show up here.") } label: {
                LibraryShortcut(icon: "clock.fill", title: "Recently played", subtitle: "\(history.tracks.count) songs")
            }
            .listRowBackground(Color.clear)

            if filter == "All" || filter == "Playlists" {
                ForEach(library.playlists, id: \.id) { p in
                    NavigationLink { LocalPlaylistView(id: p.id) } label: { LocalPlaylistRow(p: p) }
                        .listRowBackground(Color.clear)
                }
            }
            ForEach(shown, id: \.self) { c in
                NavigationLink(value: c) { CollectionRow(c: c) }
            }
            if loading && items.isEmpty && session.loggedIn {
                ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear)
            }
            Signature().frame(maxWidth: .infinity, alignment: .trailing).padding(.trailing, 10)
                .listRowBackground(Color.clear).listRowSeparator(.hidden)
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Backdrop())
        .navigationTitle("Library")
        .toolbar {
            // A new playlist is an Aalap playlist (no account needed), as on Android.
            Button { newPlaylist = true } label: { Image(systemName: "plus") }
                .accessibilityLabel("New playlist")
        }
        .alert("New playlist", isPresented: $newPlaylist) {
            TextField("Name", text: $newName)
            Button("Create") { library.create(newName); newName = "" }
            Button("Cancel", role: .cancel) { newName = "" }
        }
        .refreshable { await load() }
        .task(id: session.loggedIn) { await load() }
    }

    private func load() async {
        guard session.loggedIn else { items = []; loading = false; return }
        loading = true
        items = (try? await AalapCore.shared.library()) ?? []
        loading = false
    }
}

struct LibraryShortcut: View {
    let icon: String, title: String, subtitle: String
    var body: some View {
        HStack(spacing: 12) {
            RoundedRectangle(cornerRadius: 6).fill(.white.opacity(0.08)).frame(width: 54, height: 54)
                .overlay(Image(systemName: icon).font(.title2).foregroundStyle(Theme.accent))
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.body.weight(.medium))
                Text(subtitle).font(.caption).foregroundStyle(.secondary)
            }
        }
    }
}

/// A plain list of songs (Downloads, Recently played).
struct TrackListView: View {
    let title: String
    let tracks: [AalapTrack]
    let emptyText: String
    @EnvironmentObject private var player: Player

    var body: some View {
        List {
            if !tracks.isEmpty {
                HStack(spacing: 14) {
                    Button { player.play(tracks) } label: { Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity) }.buttonStyle(AalapButtonStyle(prominent: true))
                    Button { player.play(tracks, startAt: Int.random(in: 0..<tracks.count), shuffle: true) } label: { Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity) }.buttonStyle(AalapButtonStyle())
                }
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
            }
            ForEach(Array(tracks.enumerated()), id: \.offset) { i, t in
                TrackRow(track: t, playing: player.current?.id == t.id)
                    .contentShape(Rectangle())
                    .onTapGesture { player.playFromList(tracks, startAt: i, name: title) }
                    .trackMenu(t)
            }
            if tracks.isEmpty { Text(emptyText).foregroundStyle(.secondary).listRowBackground(Color.clear) }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Backdrop())
        .navigationTitle(title)
    }
}

struct CollectionRow: View {
    let c: AalapCollection

    var body: some View {
        HStack(spacing: 12) {
            if c.kind == "liked" {
                RoundedRectangle(cornerRadius: 6)
                    .fill(LinearGradient(colors: [Theme.accent, Theme.gold], startPoint: .topLeading, endPoint: .bottomTrailing))
                    .frame(width: 54, height: 54)
                    .overlay(Image(systemName: "heart.fill").foregroundStyle(.white))
            } else {
                Artwork(url: c.imageUrl, size: 54, round: c.kind == "artist")
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(c.title).font(.body.weight(.medium)).lineLimit(1)
                Text(c.subtitle.isEmpty ? c.kind.capitalized : c.subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
        }
        .listRowBackground(Color.clear)
    }
}

// MARK: - Playlist / album page

struct CollectionView: View {
    let collection: AalapCollection
    @EnvironmentObject private var player: Player
    @ObservedObject private var downloads = Downloads.shared
    @State private var tracks: [AalapTrack] = []
    @State private var loading = true
    @State private var filter = ""
    @State private var canEdit = false
    @State private var title = ""
    @State private var renaming = false
    @State private var editMode: EditMode = .inactive

    private var shown: [(Int, AalapTrack)] {
        let all = Array(tracks.enumerated())
        guard !filter.isEmpty else { return all }
        return all.filter { $0.1.title.localizedCaseInsensitiveContains(filter) || $0.1.artists.localizedCaseInsensitiveContains(filter) }
    }

    var body: some View {
        List {
            VStack(spacing: 12) {
                if collection.kind == "liked" {
                    Image(systemName: "heart.fill").font(.system(size: 80)).foregroundStyle(Theme.accent).frame(height: 200)
                } else {
                    Artwork(url: collection.imageUrl, size: 220)
                }
                Text(collection.title).font(.title2.bold()).multilineTextAlignment(.center)
                Text([collection.subtitle, tracks.isEmpty ? "" : "\(tracks.count) songs"].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.subheadline).foregroundStyle(.secondary)
                HStack(spacing: 14) {
                    Button { player.play(tracks) } label: {
                        Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity)
                    }.buttonStyle(AalapButtonStyle(prominent: true))
                    Button { player.play(tracks, startAt: Int.random(in: 0..<max(tracks.count, 1)), shuffle: true) } label: {
                        Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity)
                    }.buttonStyle(AalapButtonStyle())
                    Button {
                        downloads.download(tracks)
                        Toaster.shared.show("Downloading \(tracks.count) songs")
                    } label: { Image(systemName: "arrow.down.circle") }.buttonStyle(AalapButtonStyle())
                }
                .disabled(tracks.isEmpty)
            }
            .frame(maxWidth: .infinity)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)

            ForEach(shown, id: \.0) { i, t in
                TrackRow(track: t, playing: player.current?.id == t.id, downloaded: downloads.isDownloaded(t.id))
                    .contentShape(Rectangle())
                    .onTapGesture { player.play(tracks, startAt: i) }
                    .trackMenu(t)
                    .swipeActions(edge: .leading) {
                        Button { player.playNext(t) } label: { Label("Play next", systemImage: "text.insert") }.tint(Theme.accent)
                        Button { player.addToQueue(t) } label: { Label("Queue", systemImage: "text.append") }.tint(.indigo)
                    }
            }
            .onDelete(perform: canEdit && filter.isEmpty ? { idx in
                for i in idx.sorted(by: >) { removeTrack(at: i) }
            } : nil)
            .onMove(perform: canEdit && filter.isEmpty ? { from, to in moveTrack(from: from, to: to) } : nil)
            if loading { ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear) }
            else if tracks.isEmpty { Text("No songs found").foregroundStyle(.secondary).listRowBackground(Color.clear) }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Backdrop())
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $filter, prompt: "Find in \(collection.kind == "album" ? "album" : "playlist")")
        .environment(\.editMode, $editMode)
        .toolbar {
            if canEdit {
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button { renaming = true } label: { Label("Rename", systemImage: "pencil") }
                        Button { withAnimation { editMode = editMode == .active ? .inactive : .active } } label: {
                            Label(editMode == .active ? "Done" : "Edit songs", systemImage: "arrow.up.arrow.down")
                        }
                    } label: { Image(systemName: "ellipsis.circle") }
                }
            }
        }
        .alert("Rename playlist", isPresented: $renaming) {
            TextField("Name", text: $title)
            Button("Save") {
                let name = title.trimmingCharacters(in: .whitespaces)
                guard !name.isEmpty else { return }
                Task {
                    let ok = (try? await AalapCore.shared.renamePlaylist(playlistId: collection.id, name: name))?.boolValue ?? false
                    Toaster.shared.show(ok ? "Renamed" : "Couldn't rename")
                }
            }
            Button("Cancel", role: .cancel) {}
        }
        .task {
            guard tracks.isEmpty else { return }
            title = collection.title
            tracks = (try? await AalapCore.shared.open(c: collection)) ?? []
            loading = false
            if collection.kind == "playlist" {
                canEdit = (try? await AalapCore.shared.canEdit(playlistId: collection.id))?.boolValue ?? false
            }
        }
    }

    private func removeTrack(at i: Int) {
        guard tracks.indices.contains(i) else { return }
        let t = tracks.remove(at: i)
        Task {
            let ok = (try? await AalapCore.shared.removeFromPlaylist(playlistId: collection.id, trackId: t.id))?.boolValue ?? false
            if !ok { tracks.insert(t, at: min(i, tracks.count)); Toaster.shared.show("Couldn't remove it") }
        }
    }

    private func moveTrack(from: IndexSet, to: Int) {
        guard let f = from.first else { return }
        let moved = tracks[f]
        var next = tracks
        next.move(fromOffsets: from, toOffset: to)
        let before = next.firstIndex { $0.id == moved.id }.flatMap { $0 + 1 < next.count ? next[$0 + 1].id : nil }
        let old = tracks
        tracks = next
        Task {
            let ok = (try? await AalapCore.shared.moveInPlaylist(playlistId: collection.id, trackId: moved.id, beforeTrackId: before))?.boolValue ?? false
            if !ok { tracks = old; Toaster.shared.show("Couldn't move it") }
        }
    }
}

// MARK: - Artist page

struct ArtistView: View {
    let id: String
    let name: String
    @EnvironmentObject private var player: Player
    @State private var page: AalapArtistPage?
    @State private var loading = true
    @State private var showAllSongs = false

    var body: some View {
        List {
            if let p = page {
                VStack(spacing: 10) {
                    Artwork(url: p.imageUrl, size: 200, round: true)
                    Text(p.name).font(.largeTitle.bold())
                    if p.monthlyListeners > 0 {
                        Text("\(p.monthlyListeners.formatted()) monthly listeners").font(.subheadline).foregroundStyle(.secondary)
                    }
                    HStack(spacing: 14) {
                        Button { player.play(p.topTracks) } label: { Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity) }.buttonStyle(AalapButtonStyle(prominent: true))
                        Button { player.play(p.topTracks, startAt: 0, shuffle: true) } label: { Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity) }.buttonStyle(AalapButtonStyle())
                    }
                    .disabled(p.topTracks.isEmpty)
                }
                .frame(maxWidth: .infinity)
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)

                Section("Popular") {
                    ForEach(Array(p.topTracks.prefix(showAllSongs ? 10 : 5).enumerated()), id: \.offset) { i, t in
                        TrackRow(track: t, playing: player.current?.id == t.id)
                            .contentShape(Rectangle())
                            .onTapGesture { player.playFromList(p.topTracks, startAt: i, name: p.name) }
                            .trackMenu(t)
                    }
                    if p.topTracks.count > 5 && !showAllSongs {
                        Button("See more") { showAllSongs = true }.listRowBackground(Color.clear)
                    }
                }
                if !p.releases.isEmpty { row("Releases", p.releases) }
                if !p.related.isEmpty { row("Fans also like", p.related) }
                if !p.biography.isEmpty {
                    Section("About") {
                        Text(p.biography).font(.callout).foregroundStyle(.secondary).listRowBackground(Color.clear)
                    }
                }
            } else if loading {
                ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear)
            } else {
                Text("Couldn't load this artist").foregroundStyle(.secondary).listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Backdrop())
        .navigationTitle(page?.name ?? name)
        .navigationBarTitleDisplayMode(.inline)
        .task {
            guard page == nil else { return }
            // Songs the engine picked carry only the artist's name: look the artist up by it.
            var artistId = id
            if artistId.isEmpty { artistId = (try? await AalapCore.shared.artistIdByName(name: name)) ?? "" }
            if !artistId.isEmpty { page = try? await AalapCore.shared.artist(id: artistId) }
            loading = false
        }
    }

    private func row(_ title: String, _ items: [AalapCollection]) -> some View {
        Section(title) {
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 14) {
                    ForEach(Array(items.enumerated()), id: \.offset) { _, c in
                        NavigationLink(value: c) { CollectionCard(c: c) }.buttonStyle(.plain)
                    }
                }
            }
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 0))
        }
    }
}

// MARK: - Add to playlist

struct AddToPlaylistSheet: View {
    let track: AalapTrack
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var library = LibraryStore.shared
    @State private var spotifyLists: [AalapCollection] = []
    @State private var loading = false
    @State private var newName = ""
    @State private var askName = false

    var body: some View {
        NavigationStack {
            List {
                Button { askName = true } label: { Label("New playlist", systemImage: "plus") }
                    .listRowBackground(GlassRow())
                // Your Aalap playlists first (they need no account), as on Android.
                if !library.playlists.isEmpty {
                    Section("Aalap playlists") {
                        ForEach(library.playlists, id: \.id) { p in
                            Button { library.add(track, to: p); dismiss() } label: { LocalPlaylistRow(p: p) }
                                .foregroundStyle(.primary)
                                .listRowBackground(GlassRow())
                        }
                    }
                }
                if !spotifyLists.isEmpty {
                    Section("Spotify playlists") {
                        ForEach(spotifyLists, id: \.self) { c in
                            Button {
                                Task {
                                    let ok = (try? await AalapCore.shared.addToPlaylist(playlistId: c.id, track: track))?.boolValue ?? false
                                    Toaster.shared.show(ok ? "Added to \(c.title)" : "Couldn't add to \(c.title)")
                                    dismiss()
                                }
                            } label: { CollectionRow(c: c) }
                            .foregroundStyle(.primary)
                            .listRowBackground(GlassRow())
                        }
                    }
                }
                if loading { ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear) }
            }
            .scrollContentBackground(.hidden)
            .background(Backdrop())
            .navigationTitle("Add to playlist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .alert("New playlist", isPresented: $askName) {
                TextField("Name", text: $newName)
                Button("Create") { library.create(newName, with: track); newName = ""; dismiss() }
                Button("Cancel", role: .cancel) { newName = "" }
            }
            .task {
                // A song with no Spotify copy can only go into Aalap playlists.
                guard AalapCore.shared.isLoggedIn(), AalapCore.shared.isSpotifyId(id: track.id) else { return }
                loading = true
                spotifyLists = (try? await AalapCore.shared.editablePlaylists()) ?? []
                loading = false
            }
        }
        .presentationDetents([.medium, .large])
    }
}

/// An Aalap playlist in a list: its first song's cover, name and size.
struct LocalPlaylistRow: View {
    let p: AalapPlaylist

    var body: some View {
        HStack(spacing: 12) {
            if let first = p.tracks.first {
                Artwork(url: first.imageUrl, size: 54)
            } else {
                RoundedRectangle(cornerRadius: 6).fill(Theme.surfaceHigh).frame(width: 54, height: 54)
                    .overlay(Image(systemName: "music.note.list").foregroundStyle(Theme.accent))
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(p.name).font(.body.weight(.medium)).foregroundStyle(Theme.text).lineLimit(1)
                Text("\(p.tracks.count) \(p.tracks.count == 1 ? "song" : "songs") · You").font(.caption).foregroundStyle(Theme.muted)
            }
            Spacer(minLength: 0)
        }
        .contentShape(Rectangle())
    }
}

/// A playlist you made in Aalap: play, shuffle, reorder, remove songs, rename or delete it.
struct LocalPlaylistView: View {
    let id: String
    @ObservedObject private var library = LibraryStore.shared
    @EnvironmentObject private var player: Player
    @Environment(\.dismiss) private var dismiss
    @State private var askName = false
    @State private var newName = ""
    @State private var confirmDelete = false

    var body: some View {
        let p = library.playlist(id)
        let tracks = p?.tracks ?? []
        List {
            if !tracks.isEmpty {
                PlayShuffleButtons(tracks: tracks).listRowBackground(Color.clear).listRowSeparator(.hidden)
            }
            ForEach(Array(tracks.enumerated()), id: \.element.id) { i, t in
                TrackRow(track: t, playing: player.current?.id == t.id)
                    .contentShape(Rectangle())
                    .onTapGesture { player.play(tracks, startAt: i) }
                    .trackMenu(t)
            }
            .onDelete { rows in rows.map { tracks[$0].id }.forEach { library.remove($0, from: id) } }
            .onMove { from, to in if let f = from.first { library.move(in: id, from: f, to: to > f ? to - 1 : to) } }
            if tracks.isEmpty {
                Text("Add songs from any song's menu (long-press it) or the player's Playlist button.")
                    .foregroundStyle(Theme.muted).listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Backdrop())
        .navigationTitle(p?.name ?? "Playlist")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button { newName = p?.name ?? ""; askName = true } label: { Label("Rename", systemImage: "pencil") }
                    Button(role: .destructive) { confirmDelete = true } label: { Label("Delete playlist", systemImage: "trash") }
                } label: { Image(systemName: "ellipsis.circle") }
            }
            ToolbarItem(placement: .primaryAction) { EditButton() }
        }
        .alert("Rename playlist", isPresented: $askName) {
            TextField("Name", text: $newName)
            Button("Save") { library.rename(id, to: newName) }
            Button("Cancel", role: .cancel) {}
        }
        .confirmationDialog("Delete \"\(p?.name ?? "")\"?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete playlist", role: .destructive) { library.delete(id); dismiss() }
        } message: { Text("The songs stay in Aalap; only this playlist goes.") }
    }
}

/// Your liked songs (kept on the phone), newest first.
struct LikedView: View {
    @ObservedObject private var library = LibraryStore.shared
    @EnvironmentObject private var player: Player

    var body: some View {
        let tracks = library.likes
        List {
            if !tracks.isEmpty { PlayShuffleButtons(tracks: tracks).listRowBackground(Color.clear).listRowSeparator(.hidden) }
            ForEach(Array(tracks.enumerated()), id: \.element.id) { i, t in
                TrackRow(track: t, playing: player.current?.id == t.id)
                    .contentShape(Rectangle())
                    .onTapGesture { player.playFromList(tracks, startAt: i, name: "Liked Songs") }
                    .trackMenu(t)
            }
            .onDelete { rows in rows.map { tracks[$0] }.forEach { library.setLiked($0, false) } }
            if tracks.isEmpty {
                Text("Tap the heart in the player, or long-press a song and choose Like.")
                    .foregroundStyle(Theme.muted).listRowBackground(Color.clear)
            }
            Signature().frame(maxWidth: .infinity, alignment: .trailing).padding(.trailing, 10)
                .listRowBackground(Color.clear).listRowSeparator(.hidden)
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Backdrop())
        .navigationTitle("Liked songs")
    }
}

/// Play and Shuffle, in Aalap's colours.
/// Aalap's buttons (Play, Shuffle, Download…): saffron with dark bold text, or a soft fill. The iOS
/// stock styles drew Play with no icon and in a thinner font than Shuffle beside it, and their tint
/// The Home "Log in" card is glass; inside Settings' list it has no box of its own.
private struct BoxedGlass: ViewModifier {
    let boxed: Bool
    func body(content: Content) -> some View {
        if boxed { content.glass(RoundedRectangle(cornerRadius: 18, style: .continuous)) } else { content }
    }
}

/// The quiet button is glass; the main one stays solid saffron so it's clearly the one to press.
private struct GlassUnlessProminent: ViewModifier {
    let prominent: Bool
    func body(content: Content) -> some View {
        if prominent { content } else { content.glass(Capsule()) }
    }
}

/// changed with the theme; these look the same everywhere, like Android's.
struct AalapButtonStyle: ButtonStyle {
    var prominent = false
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .labelStyle(.titleAndIcon)
            .font(.headline)
            .lineLimit(1).minimumScaleFactor(0.8)
            .foregroundStyle(prominent ? Color.black : Theme.accent)
            .padding(.vertical, 13).padding(.horizontal, 16)
            .background { if prominent { Capsule().fill(Theme.accent) } }
            .modifier(GlassUnlessProminent(prominent: prominent))
            .opacity(enabled ? (configuration.isPressed ? 0.75 : 1) : 0.4)
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}

struct PlayShuffleButtons: View {
    let tracks: [AalapTrack]
    @EnvironmentObject private var player: Player

    var body: some View {
        HStack(spacing: 12) {
            Button { player.play(tracks) } label: { Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity) }
                .buttonStyle(AalapButtonStyle(prominent: true))
            Button { player.play(tracks, startAt: Int.random(in: 0..<max(tracks.count, 1)), shuffle: true) } label: {
                Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity)
            }
            .buttonStyle(AalapButtonStyle())
        }
    }
}

// MARK: - Settings

struct SettingsView: View {
    @EnvironmentObject private var session: Session
    @ObservedObject private var settings = Settings.shared
    @ObservedObject private var updater = Updater.shared
    @ObservedObject private var downloads = Downloads.shared
    @ObservedObject private var history = History.shared
    @State private var name: String?
    @State private var backupFile: URL?
    @State private var importing = false

    var body: some View {
        Form {
            Section("Account") {
                if !session.aalapName.isEmpty || !session.aalapEmail.isEmpty {
                    LabeledContent("Aalap", value: [session.aalapName, session.aalapEmail].filter { !$0.isEmpty }.joined(separator: " · "))
                }
                if session.loggedIn {
                    LabeledContent("Spotify", value: name ?? "Logged in")
                    Button("Log out", role: .destructive) { session.logOut() }
                } else {
                    LoginPrompt(boxed: false)
                }
            }
            .listRowBackground(GlassRow())
            Section {
                NavigationLink { ConnectServicesView(firstRun: false) } label: {
                    LabeledContent("Connect your music", value: session.youTubeSignedIn ? "YouTube Music ✓" : "")
                }
            } footer: { Text("YouTube Music sign-in, and the JioSaavn and Gaana backups.") }
            .listRowBackground(GlassRow())
            Section {
                Picker("Streaming quality", selection: $settings.quality) {
                    Text("High (320 kbps)").tag(320)
                    Text("Normal (160 kbps)").tag(160)
                    Text("Data saver (96 kbps)").tag(96)
                }
                Picker("Theme", selection: $settings.theme) {
                    Text("Match phone").tag("system")
                    Text("Cream (light)").tag("light")
                    Text("Indigo (dark)").tag("dark")
                }
                Toggle("Song videos", isOn: $settings.songVideos)
                Toggle("Keep playing similar songs", isOn: $settings.autoplay)
                Toggle("Minimal Home", isOn: $settings.minimalHome)
            } header: { Text("Playback") } footer: {
                Text("Song videos are the short loops some songs have behind the player. Similar songs play when your queue ends. With no internet, your downloads play. Minimal Home shows three sections up front and the rest under More for you.")
            }
            .listRowBackground(GlassRow())
            Section {
                NavigationLink("Sound") { SoundView() }
                NavigationLink("Your Wrapped") { WrappedView() }
                NavigationLink("Recommendations") { RecommendationSettingsView() }
            } footer: { Text("Your languages, how much new music you hear, and what Aalap has learned not to play.") }
            .listRowBackground(GlassRow())
            Section {
                if let f = backupFile {
                    ShareLink(item: f) { Label("Back up what Aalap learned", systemImage: "square.and.arrow.up") }
                }
                Button { importing = true } label: { Label("Restore a backup", systemImage: "square.and.arrow.down") }
            } header: { Text("Backup") } footer: {
                Text("Your plays, likes, skips and the song map. Works with backups made on Android too.")
            }
            .listRowBackground(GlassRow())
            Section("Storage") {
                LabeledContent("Downloads", value: "\(downloads.tracks.count) songs · \(ByteCountFormatter.string(fromByteCount: downloads.totalBytes, countStyle: .file))")
                Button("Clear listening history", role: .destructive) { history.clear() }
                Button("Clear image cache") { URLCache.shared.removeAllCachedResponses(); Toaster.shared.show("Cleared") }
            }
            .listRowBackground(GlassRow())
            Section {
                LabeledContent("Version", value: Updater.currentVersion)
                Toggle("Check for updates", isOn: $settings.checkUpdates)
                Button {
                    Task { await updater.check(force: true) }
                } label: {
                    HStack { Text("Check now"); if updater.checking { Spacer(); ProgressView() } }
                }
                if let u = updater.available {
                    Button("Install \(u.version)") { updater.install(u) }
                }
            } header: { Text("Updates") } footer: {
                Text("Updates come from Aalap's GitHub releases and install through SideStore.")
            }
            .listRowBackground(GlassRow())
            Section { Signature().frame(maxWidth: .infinity, alignment: .trailing).listRowBackground(Color.clear) }
        }
        .scrollContentBackground(.hidden)
        .background(Backdrop())
        .navigationTitle("Settings")
        .task { if session.loggedIn { name = try? await AalapCore.shared.userName() } }
        .onAppear { backupFile = makeBackup() }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json]) { result in
            guard case .success(let url) = result else { return }
            let ok = url.startAccessingSecurityScopedResource()
            defer { if ok { url.stopAccessingSecurityScopedResource() } }
            let text = (try? String(contentsOf: url, encoding: .utf8)) ?? ""
            Toaster.shared.show(AalapBackup.shared.restore(text: text) ? "Backup restored" : "That isn't an Aalap backup")
        }
    }

    private func makeBackup() -> URL? {
        let text = AalapBackup.shared.export(appVersion: Updater.currentVersion)
        let f = FileManager.default.temporaryDirectory.appendingPathComponent("Aalap-backup.json")
        return (try? text.write(to: f, atomically: true, encoding: .utf8)) != nil ? f : nil
    }
}

// MARK: - Pieces

struct TrackRow: View {
    let track: AalapTrack
    var playing = false
    var downloaded = false

    var body: some View {
        HStack(spacing: 12) {
            Artwork(url: track.imageUrl, size: 48)
            VStack(alignment: .leading, spacing: 3) {
                Text(track.title)
                    .font(.body.weight(.medium))
                    .foregroundStyle(playing ? Theme.accent : .primary)
                    .lineLimit(1)
                HStack(spacing: 4) {
                    if downloaded {
                        Image(systemName: "arrow.down.circle.fill").font(.caption2).foregroundStyle(Theme.accent)
                    }
                    if track.explicit_ {
                        Text("E").font(.caption2.bold()).padding(.horizontal, 3)
                            .background(.secondary.opacity(0.3), in: RoundedRectangle(cornerRadius: 2))
                    }
                    Text(track.artists).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
            }
            Spacer()
            // Some suggested songs come without a length (it's known once they play): no "0:00".
            if track.durationMs > 0 {
                Text(formatTime(Double(track.durationMs) / 1000)).font(.caption).foregroundStyle(.secondary).monospacedDigit()
            }
        }
        .listRowBackground(Color.clear)
    }
}

struct Artwork: View {
    let url: String
    let size: CGFloat
    var round = false

    var body: some View {
        // From the cover cache: instant once seen, shrunk to the size shown (3× for the screen).
        CoverImage(url: url, px: Int(size * 3))
        .frame(width: size, height: size)
        .clipShape(round ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: size > 100 ? 10 : 5)))
    }
}

struct EmptyState: View {
    let text: String
    var body: some View {
        Text(text).foregroundStyle(.secondary).frame(maxWidth: .infinity).padding(.top, 60)
    }
}

func formatTime(_ s: Double) -> String {
    guard s.isFinite, s >= 0 else { return "0:00" }
    let t = Int(s)
    return String(format: "%d:%02d", t / 60, t % 60)
}


// MARK: - Recommendations settings (the same rules and values as Android)

struct RecommendationSettingsView: View {
    var onboarding = false
    var onDone: () -> Void = {}
    private let taste = AalapTaste.shared
    @State private var levels: [String: Int] = [:]
    @State private var mix = AalapTaste.shared.mixLanguages
    @State private var discovery = Int(AalapTaste.shared.discoveryIndex())
    @State private var pace = AalapTaste.shared.followPace
    @State private var blocked = Int(AalapTaste.shared.blockedCount())

    var body: some View {
        Form {
            Section {
                ForEach(taste.languageCodes, id: \.self) { code in
                    Picker(taste.languageLabel(code: code), selection: Binding(
                        get: { levels[code] ?? 0 },
                        set: { levels[code] = $0; taste.setLevel(code: code, level: Int32($0)) }
                    )) {
                        ForEach(Array(taste.levelNames.enumerated()), id: \.offset) { i, n in Text(n).tag(i) }
                    }
                }
                Toggle("Mix languages", isOn: $mix).onChange(of: mix) { taste.mixLanguages = $0 }
            } header: { Text("Languages") } footer: {
                Text(onboarding ? "Pick the languages you listen to. Songs in an Off language never play."
                                : "Off means never. With Mix off, each queue stays in the language of the song you started.")
            }
            .listRowBackground(GlassRow())
            if !onboarding {
                Section {
                    Picker("New music", selection: $discovery) {
                        ForEach(Array(taste.discoveryNames.enumerated()), id: \.offset) { i, n in Text(n).tag(i) }
                    }
                    .onChange(of: discovery) { taste.setDiscoveryIndex(i: Int32($0)) }
                    Text(taste.discoveryBlurbs[discovery]).font(.footnote).foregroundStyle(.secondary)
                    Toggle("Follow my pace", isOn: $pace).onChange(of: pace) { taste.followPace = $0 }
                } header: { Text("Discovery") } footer: {
                    Text("Follow my pace leans mixes towards the tempo and energy you've been listening to.")
                }
            .listRowBackground(GlassRow())
                Section("Learned") {
                    LabeledContent("Songs and artists set to never play", value: "\(blocked)")
                    if blocked > 0 {
                        Button("Allow them again", role: .destructive) { taste.clearFeedback(); blocked = 0; Toaster.shared.show("Cleared") }
                    }
                }
            .listRowBackground(GlassRow())
            }
            if onboarding {
                Section {
                    Button("Continue") { taste.markLanguagesChosen(); onDone() }
                        .disabled(!levels.values.contains { $0 > 0 })
                        .frame(maxWidth: .infinity)
                }
            .listRowBackground(GlassRow())
            }
        }
        .scrollContentBackground(.hidden)
        .background(Backdrop())
        .navigationTitle(onboarding ? "Your languages" : "Recommendations")
        .navigationBarBackButtonHidden(onboarding)
        .onAppear {
            levels = Dictionary(uniqueKeysWithValues: taste.languageCodes.map { ($0, Int(taste.level(code: $0))) })
            blocked = Int(taste.blockedCount())
        }
    }
}


// MARK: - Wrapped

/// Your listening in numbers, from the on-device play log (the shared `AalapWrapped`).
struct WrappedView: View {
    @State private var days = 7
    @State private var data: AalapWrappedData?

    var body: some View {
        List {
            Picker("Period", selection: $days) {
                Text("Week").tag(7)
                Text("Month").tag(30)
                Text("Year").tag(365)
            }
            .pickerStyle(.segmented)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)

            if let d = data, d.plays > 0 {
                Section {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(d.listenerTitle).font(.title2.bold()).foregroundStyle(Theme.gold)
                        Text(d.listenerLine).foregroundStyle(.secondary)
                        if !d.peakHour.isEmpty { Text("Your peak hour: \(d.peakHour)").font(.subheadline) }
                    }
                    HStack {
                        stat("\(d.minutes)", d.minutes == 1 ? "minute" : "minutes")
                        stat("\(d.plays)", d.plays == 1 ? "play" : "plays")
                        stat("\(d.distinctSongs)", d.distinctSongs == 1 ? "song" : "songs")
                        stat("\(d.activeDays)", d.activeDays == 1 ? "day" : "days")
                    }
                }
                .listRowBackground(GlassRow())
                if !d.topSongs.isEmpty {
                    Section("Top songs") {
                        ForEach(Array(d.topSongs.enumerated()), id: \.offset) { i, s in
                            HStack(spacing: 12) {
                                Text("\(i + 1)").font(.headline).foregroundStyle(Theme.accent).frame(width: 22)
                                Artwork(url: s.imageUrl, size: 44)
                                VStack(alignment: .leading) {
                                    Text(s.name).lineLimit(1)
                                    Text(s.detail).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                }
                                Spacer()
                                Text("\(s.plays)×").foregroundStyle(.secondary)
                            }
                        }
                    }
                    .listRowBackground(GlassRow())
                }
                if !d.topArtists.isEmpty {
                    Section("Top artists") {
                        ForEach(Array(d.topArtists.enumerated()), id: \.offset) { i, a in
                            HStack(spacing: 12) {
                                Text("\(i + 1)").font(.headline).foregroundStyle(Theme.accent).frame(width: 22)
                                Artwork(url: a.imageUrl, size: 44, round: true)
                                Text(a.name).lineLimit(1)
                                Spacer()
                                Text("\(a.plays)×").foregroundStyle(.secondary)
                            }
                        }
                    }
                    .listRowBackground(GlassRow())
                }
                if let m = d.moods.first {
                    Section("Your mood") {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("\(m.title) · \(m.meaning)").font(.headline)
                            Text(m.line).foregroundStyle(.secondary)
                        }
                        ForEach(Array(d.moods.enumerated()), id: \.offset) { _, r in
                            HStack {
                                Text(r.title).frame(width: 80, alignment: .leading)
                                ProgressView(value: r.share).tint(Theme.accent)
                                Text("\(Int(r.share * 100))%").font(.caption).foregroundStyle(.secondary).frame(width: 40, alignment: .trailing)
                            }
                        }
                    }
                    .listRowBackground(GlassRow())
                }
            } else if data != nil {
                Text("Play a few songs and your Wrapped fills in here.").foregroundStyle(.secondary).listRowBackground(Color.clear)
            }
        }
        .scrollContentBackground(.hidden)
        .background(Backdrop())
        .navigationTitle("Your Wrapped")
        .task(id: days) {
            let n = Int32(days)
            data = await Task.detached { AalapWrapped.shared.build(days: n, top: 5) }.value
        }
    }

    private func stat(_ value: String, _ label: String) -> some View {
        VStack { Text(value).font(.title3.bold()); Text(label).font(.caption).foregroundStyle(.secondary) }.frame(maxWidth: .infinity)
    }
}


// MARK: - Sound

/// Equalizer (five bands, the same presets as Android) and bass boost, applied by an audio tap on the song.
struct SoundView: View {
    @ObservedObject private var sound = Sound.shared
    private let labels = AalapSound.shared.bandLabels

    var body: some View {
        Form {
            Section {
                Toggle("Equalizer", isOn: $sound.enabled)
                if sound.enabled {
                    Picker("Preset", selection: $sound.preset) {
                        ForEach(AalapSound.shared.presetKeys, id: \.self) { Text(AalapSound.shared.presetLabel(key: $0)).tag($0) }
                    }
                    HStack(alignment: .bottom, spacing: 0) {
                        ForEach(0..<5, id: \.self) { i in
                            VStack {
                                Text("\(Int(sound.custom[i]))").font(.caption2).foregroundStyle(.secondary)
                                Slider(value: Binding(get: { Double(sound.custom[i]) }, set: { v in
                                    var c = sound.custom; c[i] = Float(v.rounded()); sound.custom = c
                                    if sound.preset != "CUSTOM" { sound.preset = "CUSTOM" }
                                }), in: -12...12)
                                    .rotationEffect(.degrees(-90)).frame(width: 30, height: 140)
                                Text(labels[i]).font(.caption2)
                            }
                            .frame(maxWidth: .infinity, minHeight: 200)
                        }
                    }
                }
            } footer: { Text("Changes apply to the song that's playing. A flat equalizer and no bass boost add no processing.") }
            .listRowBackground(GlassRow())
            Section {
                VStack(alignment: .leading) {
                    Text("Bass boost").font(.subheadline)
                    Slider(value: Binding(get: { Double(sound.bass) }, set: { sound.bass = Int($0) }), in: 0...1000)
                }
            }
            .listRowBackground(GlassRow())
        }
        .scrollContentBackground(.hidden)
        .background(Backdrop())
        .navigationTitle("Sound")
    }
}


/// A small "no internet" strip saying what still works (Android's `OfflineNote`).
struct OfflineNote: View {
    let text: String
    var body: some View {
        HStack(spacing: 10) {
            Circle().fill(Color(argb: 0xFFFFB547)).frame(width: 8, height: 8)
            Text(text).font(.system(size: 13)).foregroundStyle(Theme.text)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14).padding(.vertical, 10)
        .glass(RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.horizontal, 16)
    }
}
