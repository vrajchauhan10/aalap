import SwiftUI
import WidgetKit

/// "Now playing" on the home screen: the song, artist and cover, and the last few songs on the
/// medium size. Tapping opens Aalap. The app pushes changes (song / play-pause) and asks WidgetKit
/// to refresh; there is no timer or polling here.
struct NowEntry: TimelineEntry {
    let date: Date
    let now: SharedNowPlaying?
    let cover: UIImage?
    let recent: [UIImage]
}

struct NowProvider: TimelineProvider {
    func placeholder(in context: Context) -> NowEntry {
        NowEntry(date: Date(), now: SharedNowPlaying(title: "Your music", artist: "Aalap", imageUrl: "", isPlaying: false, recent: []), cover: nil, recent: [])
    }

    func getSnapshot(in context: Context, completion: @escaping (NowEntry) -> Void) {
        Task { completion(await load()) }
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<NowEntry>) -> Void) {
        Task { completion(Timeline(entries: [await load()], policy: .never)) }
    }

    private func image(_ s: String) async -> UIImage? {
        guard let u = URL(string: s), !s.isEmpty, let (d, _) = try? await URLSession.shared.data(from: u) else { return nil }
        return UIImage(data: d)
    }

    private func load() async -> NowEntry {
        let now = SharedNowPlaying.read()
        let cover = await image(now?.imageUrl ?? "")
        var recent: [UIImage] = []
        for u in (now?.recent ?? []).prefix(4) { if let i = await image(u) { recent.append(i) } }
        return NowEntry(date: Date(), now: now, cover: cover, recent: recent)
    }
}

extension View {
    /// iOS 17 wants the widget background declared; iOS 16 takes a plain background.
    @ViewBuilder func widgetBackground(_ c: Color) -> some View {
        if #available(iOS 17.0, *) { containerBackground(for: .widget) { c } } else { padding().background(c) }
    }
}

struct NowView: View {
    @Environment(\.widgetFamily) private var family
    let e: NowEntry
    private let accent = Color(red: 1, green: 0x8A / 255, blue: 0x3D / 255)

    var body: some View {
        Group {
            if let n = e.now, !n.title.isEmpty {
                if family == .systemSmall { small(n) } else { medium(n) }
            } else {
                VStack(spacing: 6) {
                    Image(systemName: "music.note").font(.title).foregroundStyle(accent)
                    Text("Play something in Aalap").font(.footnote).multilineTextAlignment(.center).foregroundStyle(.secondary)
                }
            }
        }
        .widgetBackground(Color(red: 0x12 / 255, green: 0x0C / 255, blue: 0x22 / 255))
        .widgetURL(URL(string: "aalap://now"))
    }

    private func art(_ img: UIImage?, _ size: CGFloat) -> some View {
        Group {
            if let img { Image(uiImage: img).resizable().scaledToFill() } else { Color.white.opacity(0.1).overlay(Image(systemName: "music.note").foregroundStyle(.secondary)) }
        }
        .frame(width: size, height: size).clipShape(RoundedRectangle(cornerRadius: 10))
    }

    private func small(_ n: SharedNowPlaying) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack { art(e.cover, 56); Spacer(); Image(systemName: n.isPlaying ? "waveform" : "pause.fill").foregroundStyle(accent) }
            Spacer(minLength: 0)
            Text(n.title).font(.subheadline.weight(.semibold)).foregroundStyle(.white).lineLimit(2)
            Text(n.artist).font(.caption).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
        }
    }

    private func medium(_ n: SharedNowPlaying) -> some View {
        HStack(spacing: 14) {
            art(e.cover, 110)
            VStack(alignment: .leading, spacing: 4) {
                Label(n.isPlaying ? "Now playing" : "Paused", systemImage: n.isPlaying ? "waveform" : "pause.fill")
                    .font(.caption2.weight(.semibold)).foregroundStyle(accent)
                Text(n.title).font(.headline).foregroundStyle(.white).lineLimit(2)
                Text(n.artist).font(.subheadline).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
                Spacer(minLength: 0)
                HStack(spacing: 6) { ForEach(Array(e.recent.prefix(4).enumerated()), id: \.offset) { _, i in art(i, 30) } }
            }
            Spacer(minLength: 0)
        }
    }
}

@main
struct AalapWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "AalapNowPlaying", provider: NowProvider()) { NowView(e: $0) }
            .configurationDisplayName("Now playing")
            .description("The song Aalap is playing, and your latest songs.")
            .supportedFamilies([.systemSmall, .systemMedium])
    }
}
