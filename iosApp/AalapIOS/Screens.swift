import SwiftUI
import UniformTypeIdentifiers
import AalapShared

// MARK: - Tabs

struct RootView: View {
    @EnvironmentObject private var player: Player
    @ObservedObject private var updater = Updater.shared
    @State private var showPlayer = false
    @State private var needLanguages = !AalapTaste.shared.languagesChosen()

    var body: some View {
        TabView {
            NavigationStack { HomeView().withDestinations() }
                .withMiniPlayer($showPlayer)
                .tabItem { Label("Home", systemImage: "house.fill") }
            NavigationStack { SearchView().withDestinations() }
                .withMiniPlayer($showPlayer)
                .tabItem { Label("Search", systemImage: "magnifyingglass") }
            NavigationStack { LibraryView().withDestinations() }
                .withMiniPlayer($showPlayer)
                .tabItem { Label("Library", systemImage: "music.note.list") }
        }
        .sheet(isPresented: $showPlayer) { PlayerView() }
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

    fileprivate func withMiniPlayer(_ show: Binding<Bool>) -> some View {
        safeAreaInset(edge: .bottom) { MiniPlayer(showPlayer: show) }
    }

    /// Long-press menu for a song: play next, queue, like, add to playlist, download, artist.
    func trackMenu(_ t: AalapTrack) -> some View {
        modifier(TrackMenu(track: t))
    }
}

struct TrackMenu: ViewModifier {
    let track: AalapTrack
    @EnvironmentObject private var player: Player
    @EnvironmentObject private var session: Session
    @ObservedObject private var downloads = Downloads.shared
    @State private var addToPlaylist = false

    func body(content: Content) -> some View {
        content
            .contextMenu {
                Button { player.playNext(track) } label: { Label("Play next", systemImage: "text.insert") }
                Button { player.addToQueue(track) } label: { Label("Add to queue", systemImage: "text.append") }
                Button { player.startRadio(track) } label: { Label("Start radio", systemImage: "dot.radiowaves.left.and.right") }
                if session.loggedIn {
                    Button {
                        Task {
                            let liked = (try? await AalapCore.shared.isLiked(trackId: track.id))?.boolValue ?? false
                            let now = (try? await AalapCore.shared.setLiked(track: track, liked: !liked))?.boolValue ?? liked
                            Toaster.shared.show(now ? "Added to Liked Songs" : "Removed from Liked Songs")
                        }
                    } label: { Label("Like / Unlike", systemImage: "heart") }
                    Button { addToPlaylist = true } label: { Label("Add to playlist", systemImage: "plus.square.on.square") }
                }
                if downloads.isDownloaded(track.id) {
                    Button(role: .destructive) { downloads.remove(track) } label: { Label("Remove download", systemImage: "trash") }
                } else {
                    Button { downloads.download(track) } label: { Label("Download", systemImage: "arrow.down.circle") }
                }
                if !track.artistId.isEmpty {
                    NavigationLink(value: AalapCollection(id: track.artistId, kind: "artist", title: track.artists.components(separatedBy: ",").first ?? "", subtitle: "Artist", imageUrl: "")) {
                        Label("Go to artist", systemImage: "person")
                    }
                }
                Menu {
                    Button { AalapTaste.shared.feedback(track: track, kind: "more"); Toaster.shared.show("More like this") } label: { Label("More like this", systemImage: "hand.thumbsup") }
                    Button { AalapTaste.shared.feedback(track: track, kind: "less"); Toaster.shared.show("Less like this") } label: { Label("Less like this", systemImage: "hand.thumbsdown") }
                    Button(role: .destructive) { AalapTaste.shared.feedback(track: track, kind: "song"); Toaster.shared.show("Won't play this song") } label: { Label("Don't play this song", systemImage: "nosign") }
                    Button(role: .destructive) { AalapTaste.shared.feedback(track: track, kind: "artist"); Toaster.shared.show("Won't play this artist") } label: { Label("Don't play this artist", systemImage: "person.crop.circle.badge.xmark") }
                } label: { Label("Recommendations", systemImage: "wand.and.stars") }
                ShareLink(item: URL(string: "https://open.spotify.com/track/\(track.id)")!) { Label("Share", systemImage: "square.and.arrow.up") }
            }
            .sheet(isPresented: $addToPlaylist) { AddToPlaylistSheet(track: track) }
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
    @State private var sections: [AalapSection] = []
    @State private var mixes: [AalapMix] = []
    @State private var loading = true

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 26) {
                if !session.loggedIn { LoginPrompt() }
                if !history.tracks.isEmpty {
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
                }
                NavigationLink { WrappedView() } label: {
                    HStack {
                        Image(systemName: "sparkles").foregroundStyle(Theme.gold)
                        Text("Your Wrapped").font(.headline)
                        Spacer()
                        Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
                    }
                    .padding(14)
                    .background(RoundedRectangle(cornerRadius: 12).fill(Theme.accent.opacity(0.18)))
                    .padding(.horizontal)
                }
                .buttonStyle(.plain)
                if !mixes.isEmpty {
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
                }
                ForEach(Array(sections.enumerated()), id: \.offset) { _, s in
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
                if loading && sections.isEmpty {
                    ProgressView().frame(maxWidth: .infinity).padding(.top, 60)
                } else if sections.isEmpty && session.loggedIn {
                    EmptyState(text: "Couldn't load Home. Pull down to try again.")
                }
            }
            .padding(.vertical)
        }
        .background(Theme.background)
        .navigationTitle(greeting)
        .refreshable { await load(); mixes = await MixStore.shared.mixes(recent: history.tracks, force: true) }
        .task(id: session.loggedIn) { await load() }
        .task { mixes = await MixStore.shared.mixes(recent: history.tracks) }
        .toolbar {
            NavigationLink { SettingsView() } label: { Image(systemName: "gearshape") }
        }
    }

    private var greeting: String {
        let h = Calendar.current.component(.hour, from: Date())
        return h < 12 ? "Good morning" : h < 17 ? "Good afternoon" : "Good evening"
    }

    private func load() async {
        loading = true
        if session.loggedIn {
            sections = (try? await AalapCore.shared.home()) ?? []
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

struct LoginPrompt: View {
    @EnvironmentObject private var session: Session
    @State private var showLogin = false

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text("Log in for your music").font(.headline)
                Text("Your Home, Liked Songs and playlists").font(.footnote).foregroundStyle(.secondary)
            }
            Spacer()
            Button("Log in") { showLogin = true }.buttonStyle(.borderedProminent)
        }
        .padding()
        .background(.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 14))
        .padding(.horizontal)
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
                    Button { player.play(mix.tracks) } label: { Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent)
                    Button { player.play(mix.tracks, startAt: 0, shuffle: true) } label: { Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity) }.buttonStyle(.bordered)
                    Button { downloads.download(mix.tracks); Toaster.shared.show("Downloading \(mix.tracks.count) songs") } label: { Image(systemName: "arrow.down.circle") }.buttonStyle(.bordered)
                }.controlSize(.large)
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
        .listStyle(.plain).scrollContentBackground(.hidden).background(Theme.background)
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
    @EnvironmentObject private var player: Player

    var body: some View {
        List {
            if let r = result {
                if !r.tracks.isEmpty {
                    Section("Songs") {
                        ForEach(Array(r.tracks.enumerated()), id: \.offset) { i, t in
                            TrackRow(track: t, playing: player.current?.id == t.id)
                                .contentShape(Rectangle())
                                .onTapGesture { player.play(r.tracks, startAt: i) }
                                .trackMenu(t)
                        }
                    }
                }
                if !r.collections.isEmpty {
                    Section("Artists, albums & playlists") {
                        ForEach(Array(r.collections.enumerated()), id: \.offset) { _, c in
                            NavigationLink(value: c) { CollectionRow(c: c) }
                        }
                    }
                }
                if r.tracks.isEmpty && r.collections.isEmpty && !searching {
                    Text("No results").foregroundStyle(.secondary)
                }
            } else if searching {
                ProgressView().frame(maxWidth: .infinity)
            } else {
                Section("Try") {
                    ForEach(["Arijit Singh", "Punjabi hits", "Lofi", "Hanuman Chalisa", "Garba", "Top 50 India"], id: \.self) { q in
                        Button(q) { query = q }.listRowBackground(Color.clear)
                    }
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .navigationTitle("Search")
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Songs, artists, albums, playlists")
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
            searching = false
        }
    }
}

// MARK: - Library

struct LibraryView: View {
    @EnvironmentObject private var session: Session
    @ObservedObject private var downloads = Downloads.shared
    @ObservedObject private var history = History.shared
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
                LoginPrompt().listRowBackground(Color.clear).listRowInsets(EdgeInsets())
            }
            Picker("Show", selection: $filter) {
                ForEach(["All", "Playlists", "Albums", "Artists"], id: \.self) { Text($0) }
            }
            .pickerStyle(.segmented)
            .listRowBackground(Color.clear)

            NavigationLink { TrackListView(title: "Downloads", tracks: downloads.tracks, emptyText: "Long-press a song (or use Download on a playlist) to keep it on your phone.") } label: {
                LibraryShortcut(icon: "arrow.down.circle.fill", title: "Downloads", subtitle: "\(downloads.tracks.count) songs · plays offline")
            }
            .listRowBackground(Color.clear)
            NavigationLink { TrackListView(title: "Recently played", tracks: history.tracks, emptyText: "Songs you play show up here.") } label: {
                LibraryShortcut(icon: "clock.fill", title: "Recently played", subtitle: "\(history.tracks.count) songs")
            }
            .listRowBackground(Color.clear)

            ForEach(Array(shown.enumerated()), id: \.offset) { _, c in
                NavigationLink(value: c) { CollectionRow(c: c) }
            }
            if loading && items.isEmpty && session.loggedIn {
                ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .navigationTitle("Library")
        .toolbar {
            if session.loggedIn {
                Button { newPlaylist = true } label: { Image(systemName: "plus") }
            }
        }
        .alert("New playlist", isPresented: $newPlaylist) {
            TextField("Name", text: $newName)
            Button("Create") {
                let name = newName
                newName = ""
                Task {
                    if (try? await AalapCore.shared.createPlaylist(name: name, track: nil)) != nil {
                        Toaster.shared.show("Created \"\(name)\"")
                        await load()
                    } else { Toaster.shared.show("Couldn't create the playlist") }
                }
            }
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
                    Button { player.play(tracks) } label: { Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent)
                    Button { player.play(tracks, startAt: Int.random(in: 0..<tracks.count), shuffle: true) } label: { Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity) }.buttonStyle(.bordered)
                }
                .controlSize(.large)
                .listRowBackground(Color.clear)
            }
            ForEach(Array(tracks.enumerated()), id: \.offset) { i, t in
                TrackRow(track: t, playing: player.current?.id == t.id)
                    .contentShape(Rectangle())
                    .onTapGesture { player.play(tracks, startAt: i) }
                    .trackMenu(t)
            }
            if tracks.isEmpty { Text(emptyText).foregroundStyle(.secondary).listRowBackground(Color.clear) }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .background(Theme.background)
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
                    }.buttonStyle(.borderedProminent)
                    Button { player.play(tracks, startAt: Int.random(in: 0..<max(tracks.count, 1)), shuffle: true) } label: {
                        Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity)
                    }.buttonStyle(.bordered)
                    Button {
                        downloads.download(tracks)
                        Toaster.shared.show("Downloading \(tracks.count) songs")
                    } label: { Image(systemName: "arrow.down.circle") }.buttonStyle(.bordered)
                }
                .disabled(tracks.isEmpty)
                .controlSize(.large)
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
        .background(Theme.background)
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
                        Button { player.play(p.topTracks) } label: { Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent)
                        Button { player.play(p.topTracks, startAt: 0, shuffle: true) } label: { Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity) }.buttonStyle(.bordered)
                    }
                    .controlSize(.large)
                    .disabled(p.topTracks.isEmpty)
                }
                .frame(maxWidth: .infinity)
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)

                Section("Popular") {
                    ForEach(Array(p.topTracks.prefix(showAllSongs ? 10 : 5).enumerated()), id: \.offset) { i, t in
                        TrackRow(track: t, playing: player.current?.id == t.id)
                            .contentShape(Rectangle())
                            .onTapGesture { player.play(p.topTracks, startAt: i) }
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
        .background(Theme.background)
        .navigationTitle(page?.name ?? name)
        .navigationBarTitleDisplayMode(.inline)
        .task {
            guard page == nil else { return }
            page = try? await AalapCore.shared.artist(id: id)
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
    @State private var lists: [AalapCollection] = []
    @State private var loading = true
    @State private var newName = ""
    @State private var askName = false

    var body: some View {
        NavigationStack {
            List {
                Button { askName = true } label: { Label("New playlist", systemImage: "plus") }
                ForEach(Array(lists.enumerated()), id: \.offset) { _, c in
                    Button {
                        Task {
                            let ok = (try? await AalapCore.shared.addToPlaylist(playlistId: c.id, track: track))?.boolValue ?? false
                            Toaster.shared.show(ok ? "Added to \(c.title)" : "Couldn't add to \(c.title)")
                            dismiss()
                        }
                    } label: { CollectionRow(c: c) }
                    .foregroundStyle(.primary)
                }
                if loading { ProgressView().frame(maxWidth: .infinity) }
            }
            .navigationTitle("Add to playlist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .alert("New playlist", isPresented: $askName) {
                TextField("Name", text: $newName)
                Button("Create") {
                    let name = newName
                    Task {
                        let made = try? await AalapCore.shared.createPlaylist(name: name, track: track)
                        Toaster.shared.show(made != nil ? "Added to \(name)" : "Couldn't create the playlist")
                        dismiss()
                    }
                }
                Button("Cancel", role: .cancel) {}
            }
            .task {
                lists = (try? await AalapCore.shared.editablePlaylists()) ?? []
                loading = false
            }
        }
        .presentationDetents([.medium, .large])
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
                if session.loggedIn {
                    LabeledContent("Spotify", value: name ?? "Logged in")
                    Button("Log out", role: .destructive) { session.logOut() }
                } else {
                    LoginPrompt().listRowInsets(EdgeInsets())
                }
            }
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
                Toggle("Offline mode", isOn: $settings.offlineMode)
            } header: { Text("Playback") } footer: {
                Text("Song videos are the short loops some songs have behind the player. Similar songs play when your queue ends. Offline mode plays only your downloads.")
            }
            Section {
                NavigationLink("Sound") { SoundView() }
                NavigationLink("Your Wrapped") { WrappedView() }
                NavigationLink("Recommendations") { RecommendationSettingsView() }
            } footer: { Text("Your languages, how much new music you hear, and what Aalap has learned not to play.") }
            Section {
                if let f = backupFile {
                    ShareLink(item: f) { Label("Back up what Aalap learned", systemImage: "square.and.arrow.up") }
                }
                Button { importing = true } label: { Label("Restore a backup", systemImage: "square.and.arrow.down") }
            } header: { Text("Backup") } footer: {
                Text("Your plays, likes, skips and the song map. Works with backups made on Android too.")
            }
            Section("Storage") {
                LabeledContent("Downloads", value: "\(downloads.tracks.count) songs · \(ByteCountFormatter.string(fromByteCount: downloads.totalBytes, countStyle: .file))")
                Button("Clear listening history", role: .destructive) { history.clear() }
                Button("Clear image cache") { URLCache.shared.removeAllCachedResponses(); Toaster.shared.show("Cleared") }
            }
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
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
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
            Text(formatTime(Double(track.durationMs) / 1000)).font(.caption).foregroundStyle(.secondary).monospacedDigit()
        }
        .listRowBackground(Color.clear)
    }
}

struct Artwork: View {
    let url: String
    let size: CGFloat
    var round = false

    var body: some View {
        AsyncImage(url: URL(string: url)) { phase in
            if let image = phase.image {
                image.resizable().scaledToFill()
            } else {
                ZStack {
                    Color.white.opacity(0.08)
                    Image(systemName: "music.note").foregroundStyle(.secondary)
                }
            }
        }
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
                Section("Learned") {
                    LabeledContent("Songs and artists set to never play", value: "\(blocked)")
                    if blocked > 0 {
                        Button("Allow them again", role: .destructive) { taste.clearFeedback(); blocked = 0; Toaster.shared.show("Cleared") }
                    }
                }
            }
            if onboarding {
                Section {
                    Button("Continue") { taste.markLanguagesChosen(); onDone() }
                        .disabled(!levels.values.contains { $0 > 0 })
                        .frame(maxWidth: .infinity)
                }
            }
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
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

            if let d = data, d.plays > 0 {
                Section {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(d.listenerTitle).font(.title2.bold()).foregroundStyle(Theme.gold)
                        Text(d.listenerLine).foregroundStyle(.secondary)
                        if !d.peakHour.isEmpty { Text("Your peak hour: \(d.peakHour)").font(.subheadline) }
                    }
                    HStack {
                        stat("\(d.minutes)", "minutes")
                        stat("\(d.plays)", "plays")
                        stat("\(d.distinctSongs)", "songs")
                        stat("\(d.activeDays)", "days")
                    }
                }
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
                }
            } else if data != nil {
                Text("Play a few songs and your Wrapped fills in here.").foregroundStyle(.secondary).listRowBackground(Color.clear)
            }
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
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
            Section {
                VStack(alignment: .leading) {
                    Text("Bass boost").font(.subheadline)
                    Slider(value: Binding(get: { Double(sound.bass) }, set: { sound.bass = Int($0) }), in: 0...1000)
                }
            }
        }
        .scrollContentBackground(.hidden)
        .background(Theme.background)
        .navigationTitle("Sound")
    }
}
