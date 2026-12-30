import SwiftUI
import AalapShared

/// Aaj ka Aalap on the iPhone: today's 30 (built by `AalapToday`, the same recipe as Android), the
/// Home card and its page. Built once a day; opening Home again shows the kept list at once.
@MainActor
final class TodayStore: ObservableObject {
    static let shared = TodayStore()
    @Published private(set) var songs: [AalapTodaySong] = AalapToday.shared.cached()
    @Published private(set) var updatedAt: Int64 = AalapToday.shared.updatedAt()
    private var loading = false

    var tracks: [AalapTrack] { songs.map(\.track) }

    /// Today's list: the kept one if it's from today, else built now (charts, your taste, likes).
    func load(force: Bool = false) async {
        if loading { return }
        if !force, songs.count >= 25, AalapToday.shared.updatedAt() > 0 { return }
        loading = true
        defer { loading = false }
        if let list = try? await AalapToday.shared.playlist(force: force), !list.isEmpty {
            songs = list
            updatedAt = AalapToday.shared.updatedAt()
        }
    }
}

/// Each reason's colour on the song tags, as on Android (`reasonColor`).
func reasonColor(_ reason: String) -> Color {
    switch reason {
    case "Your taste": return Color(red: 1, green: 0.54, blue: 0.24)
    case "Trending": return Color(red: 0.90, green: 0.22, blue: 0.48)
    case "Top hit": return Color(red: 0.43, green: 0.55, blue: 1)
    default: return Color(red: 1, green: 0.77, blue: 0.42) // Liked
    }
}

private let cream = Color(red: 1, green: 0.95, blue: 0.88)

/// Android's Aaj ka Aalap posters, drawn by Android itself and kept as pictures (asset catalog
/// "PosterNNN", names in the "Posters" data asset), so the iPhone shows exactly the same artwork.
/// Empty until they're exported (then the card falls back to its three drawn designs).
enum PosterCatalog {
    struct Entry: Decodable { let craft: String; let origin: String }
    static let entries: [Entry] = {
        guard let data = NSDataAsset(name: "Posters")?.data else { return [] }
        return (try? JSONDecoder().decode([Entry].self, from: data)) ?? []
    }()
    static func imageName(_ i: Int) -> String { String(format: "Poster%03d", i) }
}

/// A new poster each time you open Aalap, and the shuffle button for the next one; every design
/// shows once before any repeats (Android's `PosterRotation`).
@MainActor
final class PosterRotation: ObservableObject {
    static let shared = PosterRotation()
    private let d = UserDefaults.standard
    @Published private(set) var index: Int
    private var count: Int { max(PosterCatalog.entries.count, 3) }
    private var leftAt: Date?

    private init() {
        index = d.integer(forKey: "poster.index")
        next() // opening Aalap brings a new one
    }

    /// The next design in the round; a new random round once all have shown.
    func next() {
        var order = d.array(forKey: "poster.order") as? [Int] ?? []
        var pos = d.integer(forKey: "poster.pos")
        if order.count != count || pos >= order.count {
            let last = order.last
            order = Array(0..<count).shuffled()
            if order.first == last, order.count > 1 { order.swapAt(0, order.count - 1) }
            pos = 0
        }
        index = order[pos]
        d.set(order, forKey: "poster.order"); d.set(pos + 1, forKey: "poster.pos"); d.set(index, forKey: "poster.index")
    }

    /// Away five minutes or more counts as opening Aalap again.
    func left() { leftAt = Date() }
    func back() { if let t = leftAt, Date().timeIntervalSince(t) >= 300 { next() }; leftAt = nil }
}

/// The Home card: title, what's in it, a hand-drawn poster (shuffle for another), and play.
struct TodayCard: View {
    @ObservedObject private var store = TodayStore.shared
    @ObservedObject private var rotation = PosterRotation.shared
    var action = "Open today's 30"
    let onPlay: () -> Void

    private var updated: String? {
        guard store.updatedAt > 0 else { return nil }
        let d = Date(timeIntervalSince1970: TimeInterval(store.updatedAt) / 1000)
        return d.formatted(date: .omitted, time: .shortened)
    }

    var body: some View {
        if PosterCatalog.entries.isEmpty { drawnCard } else { posterCard }
    }

    /// Android's card: the poster fills it (its own panel sits behind the words on the left).
    private var posterCard: some View {
        let i = rotation.index % PosterCatalog.entries.count
        let e = PosterCatalog.entries[i]
        return words
            .padding(18)
            .frame(maxWidth: .infinity, minHeight: 212, alignment: .leading)
            .background {
                Image(PosterCatalog.imageName(i)).resizable().scaledToFill()
                    .transition(.opacity)
                    .id(i)
            }
            .overlay(alignment: .topTrailing) { shuffleButton }
            .overlay(alignment: .bottomTrailing) {
                Text("\(e.craft) · \(e.origin)".uppercased())
                    .font(.system(size: 8, weight: .semibold)).tracking(1.2).foregroundStyle(.white).lineLimit(1)
                    .padding(.horizontal, 8).padding(.vertical, 3)
                    .background(Capsule().fill(Color(argb: 0xFF100B1C).opacity(0.8)))
                    .padding(12)
            }
            .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
            .shadow(color: .black.opacity(0.25), radius: 12, y: 6)
            .animation(.easeInOut(duration: 0.45), value: i)
    }

    /// Shuffle: the next design in the round (none repeats until all have shown).
    private var shuffleButton: some View {
        Button { withAnimation(.easeInOut(duration: 0.45)) { rotation.next() } } label: {
            Image(systemName: "shuffle").font(.system(size: 13, weight: .bold)).foregroundStyle(.white)
                .frame(width: 32, height: 32).background(Circle().fill(Color(argb: 0xFF100B1C).opacity(0.8)))
        }
        .buttonStyle(.plain)
        .padding(10)
        .accessibilityLabel("Shuffle design")
    }

    private var words: some View {
            VStack(alignment: .leading, spacing: 6) {
                Text("AALAP PLAYLIST FOR TODAY").font(.system(size: 10, weight: .semibold)).tracking(1.6).foregroundStyle(cream).lineLimit(1)
                Text("Aaj ka Aalap").font(.system(size: 26, weight: .bold)).foregroundStyle(.white).lineLimit(1).minimumScaleFactor(0.8)
                Text("\(store.songs.isEmpty ? 30 : store.songs.count) songs · new every morning").font(.system(size: 11)).foregroundStyle(cream.opacity(0.9))
                ChipFlow(items: ["Trending", "Your taste", "Top hits", "Your likes"]).padding(.vertical, 6)
                HStack(spacing: 12) {
                    Button(action: onPlay) {
                        Image(systemName: "play.fill").font(.system(size: 16, weight: .bold)).foregroundStyle(Theme.accent)
                            .frame(width: 44, height: 44).background(Circle().fill(Color.black.opacity(0.55)))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Play today's 30")
                    VStack(alignment: .leading, spacing: 2) {
                        Text(action).font(.system(size: 13, weight: .semibold)).foregroundStyle(.white)
                        if let updated { Text("Updated \(updated)").font(.system(size: 10)).foregroundStyle(cream.opacity(0.85)) }
                    }
                }
            }
    }

    /// Before the posters are exported: the words beside one of three drawn designs.
    private var drawnCard: some View {
        HStack(spacing: 0) {
            words
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            TodayPoster(design: rotation.index % 3)
                .frame(width: 118)
                .clipped()
                .overlay(alignment: .topTrailing) { shuffleButton }
        }
        .background(
            LinearGradient(colors: [Color(red: 0.16, green: 0.20, blue: 0.24), Color(red: 0.12, green: 0.14, blue: 0.18)],
                           startPoint: .topLeading, endPoint: .bottomTrailing)
        )
        .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 24, style: .continuous).strokeBorder(Color.white.opacity(0.10)))
        .shadow(color: .black.opacity(0.25), radius: 12, y: 6)
    }
}

/// The small labels on the card, wrapping onto a second line on narrow phones.
private struct ChipFlow: View {
    let items: [String]
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) { ForEach(items.prefix(2), id: \.self, content: chip) }
            HStack(spacing: 6) { ForEach(items.dropFirst(2), id: \.self, content: chip) }
        }
    }
    private func chip(_ s: String) -> some View {
        Text(s).font(.system(size: 11, weight: .medium)).foregroundStyle(cream)
            .padding(.horizontal, 10).padding(.vertical, 5)
            .background(Capsule().fill(Color.black.opacity(0.28)))
    }
}

/// A hand-drawn poster, one of a few designs picked by the date (marigold mandala, paisley drops,
/// woven stripes), as Android's card changes poster daily. Drawn once; nothing animates.
struct TodayPoster: View {
    let design: Int

    var body: some View {
        Canvas { ctx, size in
            let marigold = Color(red: 1, green: 0.77, blue: 0.42)
            let saffron = Color(red: 0.88, green: 0.40, blue: 0.11)
            ctx.fill(Path(CGRect(origin: .zero, size: size)), with: .color(Color(red: 0.95, green: 0.90, blue: 0.82)))
            switch design {
            case 0: // Marigold mandala: rings of petals around a centre.
                let c = CGPoint(x: size.width / 2, y: size.height / 2)
                for (ring, count) in [(18.0, 8), (34.0, 12), (52.0, 16), (72.0, 20)] {
                    for i in 0..<count {
                        let a = Double(i) / Double(count) * 2 * .pi
                        let p = CGPoint(x: c.x + cos(a) * ring, y: c.y + sin(a) * ring)
                        let petal = Path(ellipseIn: CGRect(x: p.x - 5, y: p.y - 9, width: 10, height: 18))
                            .applying(CGAffineTransform(translationX: -p.x, y: -p.y).concatenating(CGAffineTransform(rotationAngle: a + .pi / 2)).concatenating(CGAffineTransform(translationX: p.x, y: p.y)))
                        ctx.fill(petal, with: .color(ring.truncatingRemainder(dividingBy: 36) < 18 ? saffron : marigold))
                    }
                }
                ctx.fill(Path(ellipseIn: CGRect(x: c.x - 9, y: c.y - 9, width: 18, height: 18)), with: .color(saffron))
            case 1: // Paisley drops in offset rows.
                var y: CGFloat = 8; var row = 0
                while y < size.height + 20 {
                    var x: CGFloat = row % 2 == 0 ? 10 : 32
                    while x < size.width + 20 {
                        var drop = Path()
                        drop.move(to: CGPoint(x: x, y: y))
                        drop.addCurve(to: CGPoint(x: x, y: y + 26), control1: CGPoint(x: x + 18, y: y + 4), control2: CGPoint(x: x + 14, y: y + 26))
                        drop.addCurve(to: CGPoint(x: x, y: y), control1: CGPoint(x: x - 12, y: y + 22), control2: CGPoint(x: x - 4, y: y + 6))
                        ctx.fill(drop, with: .color(row % 2 == 0 ? saffron : marigold))
                        ctx.fill(Path(ellipseIn: CGRect(x: x - 1, y: y + 14, width: 6, height: 6)), with: .color(Color(red: 0.95, green: 0.90, blue: 0.82)))
                        x += 44
                    }
                    y += 34; row += 1
                }
            default: // Woven stripes with a few saffron chevrons.
                var x: CGFloat = -size.height
                while x < size.width {
                    var stripe = Path()
                    stripe.move(to: CGPoint(x: x, y: size.height)); stripe.addLine(to: CGPoint(x: x + size.height, y: 0))
                    ctx.stroke(stripe, with: .color(Color(red: 0.35, green: 0.40, blue: 0.36)), lineWidth: 5)
                    x += 14
                }
                for i in 0..<5 {
                    let cy = CGFloat(30 + i * 42); let cx = size.width * (i % 2 == 0 ? 0.35 : 0.65)
                    var v = Path(); v.move(to: CGPoint(x: cx - 10, y: cy - 6)); v.addLine(to: CGPoint(x: cx, y: cy + 4)); v.addLine(to: CGPoint(x: cx + 10, y: cy - 6))
                    ctx.stroke(v, with: .color(saffron), lineWidth: 3)
                }
            }
        }
        .overlay(alignment: .leading) {
            // The perforated edge between the text and the poster, as on Android.
            VStack(spacing: 5) { ForEach(0..<40, id: \.self) { _ in Circle().fill(Color.black.opacity(0.35)).frame(width: 3, height: 3) } }
                .frame(maxHeight: .infinity).clipped().padding(.leading, 4)
        }
    }
}

/// The page: the card, what today's list is made of, Play / Shuffle and the 30 with why each is there.
struct TodayView: View {
    @EnvironmentObject private var player: Player
    @ObservedObject private var store = TodayStore.shared

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 14) {
                TodayCard(action: "Play") { play(0) }
                    .padding(.horizontal)
                let counts = Dictionary(grouping: store.songs, by: \.reason).mapValues(\.count)
                HStack(spacing: 8) {
                    ForEach(["Trending", "Top hit", "Your taste", "Liked"], id: \.self) { r in
                        Text("\(counts[r] ?? 0) \(r == "Liked" ? "liked" : r.lowercased())")
                            .font(.caption.weight(.semibold)).foregroundStyle(reasonColor(r))
                            .padding(.horizontal, 10).padding(.vertical, 5)
                            .background(Capsule().fill(reasonColor(r).opacity(0.12)))
                            .lineLimit(1).fixedSize()
                    }
                }
                .padding(.horizontal)
                HStack(spacing: 10) {
                    Button("Play") { play(0) }.buttonStyle(AalapButtonStyle(prominent: true))
                    Button("Shuffle") { if !store.tracks.isEmpty { player.play(store.tracks, startAt: 0, shuffle: true) } }
                        .buttonStyle(AalapButtonStyle())
                }
                .padding(.horizontal)
                if store.songs.isEmpty {
                    ProgressView().frame(maxWidth: .infinity).padding(40)
                }
                ForEach(Array(store.songs.enumerated()), id: \.offset) { i, s in
                    HStack(spacing: 12) {
                        Text("\(i + 1)").font(.footnote).foregroundStyle(Theme.muted).frame(width: 24, alignment: .leading)
                        Artwork(url: s.track.imageUrl, size: 48)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(s.track.title).font(.subheadline.weight(.medium)).foregroundStyle(player.current?.id == s.track.id ? Theme.accent : Theme.text).lineLimit(1)
                            Text(s.track.artists).font(.caption).foregroundStyle(Theme.muted).lineLimit(1)
                        }
                        Spacer(minLength: 8)
                        Text(s.reason).font(.caption2.weight(.semibold)).foregroundStyle(reasonColor(s.reason))
                            .padding(.horizontal, 8).padding(.vertical, 4)
                            .overlay(Capsule().strokeBorder(reasonColor(s.reason).opacity(0.6)))
                            .lineLimit(1).fixedSize()
                    }
                    .padding(.horizontal)
                    .contentShape(Rectangle())
                    .onTapGesture { play(i) }
                    .trackMenu(s.track)
                }
            }
            .padding(.vertical)
        }
        .background(Backdrop())
        .navigationTitle("Aaj ka Aalap")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await store.load(force: true) }
        .task { await store.load() }
    }

    /// Plays today's 30 in order from [i], as Android does (then similar songs when it ends).
    private func play(_ i: Int) {
        guard !store.tracks.isEmpty else { return }
        player.play(store.tracks, startAt: i)
    }
}

/// Edit Home: Minimal Home, then each section with a switch, dragged to reorder (Android's
/// "Sections on Home" dialog). Aaj ka Aalap is always first.
struct EditHomeView: View {
    @ObservedObject private var settings = Settings.shared
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Toggle(isOn: $settings.minimalHome) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Minimal Home")
                            Text("Only the first 3 sections up front; the rest under More for you").font(.caption).foregroundStyle(Theme.muted)
                        }
                    }
                    .tint(Theme.accent)
                }
                Section {
                    HStack {
                        Text("Aaj ka Aalap")
                        Spacer()
                        Text("Always first").font(.caption).foregroundStyle(Theme.muted)
                    }
                    ForEach(settings.homeOrder, id: \.self) { key in
                        Toggle(settings.homeLabel(key), isOn: Binding(
                            get: { !settings.homeHidden.contains(key) },
                            set: { on in if on { settings.homeHidden.remove(key) } else { settings.homeHidden.insert(key) } }
                        ))
                        .tint(Theme.accent)
                    }
                    .onMove { from, to in settings.homeOrder.move(fromOffsets: from, toOffset: to) }
                } header: {
                    Text("Sections on Home")
                } footer: {
                    Text("Drag to change the order. Turned-off sections are hidden.")
                }
                Section {
                    Button("Reset order") { settings.resetHomeOrder(); settings.homeHidden = [] }
                        .foregroundStyle(Theme.accent)
                }
            }
            .environment(\.editMode, .constant(.active))
            .scrollContentBackground(.hidden)
            .background(Backdrop())
            .navigationTitle("Edit Home")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() }.foregroundStyle(Theme.accent) } }
        }
    }
}

/// The maker's mark, small and light: "crafted by" in Great Vibes and the "V" in Parisienne, as on
/// Android. Placed in a bottom corner, never centred.
struct Signature: View {
    var size: CGFloat = 17
    var body: some View {
        (Text("crafted by ").font(.custom("GreatVibes-Regular", fixedSize: size))
         + Text("V").font(.custom("Parisienne-Regular", fixedSize: size + 1)))
            .foregroundStyle(Theme.muted.opacity(0.6))
            .accessibilityLabel("Crafted by V")
    }
}
