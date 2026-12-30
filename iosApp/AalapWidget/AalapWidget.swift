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

    /// The cover shrunk to the size the widget shows: iOS refuses a widget whose pictures are too
    /// big (it then shows an empty box), and full covers are 1000+ pixels.
    private func image(_ s: String, px: CGFloat) async -> UIImage? {
        guard let u = URL(string: s), !s.isEmpty, let (d, _) = try? await URLSession.shared.data(from: u),
              let full = UIImage(data: d) else { return nil }
        return await full.byPreparingThumbnail(ofSize: CGSize(width: px, height: px)) ?? full
    }

    private func load() async -> NowEntry {
        let now = SharedNowPlaying.read()
        let cover = await image(now?.imageUrl ?? "", px: 360)
        var recent: [UIImage] = []
        for u in (now?.recent ?? []).prefix(4) { if let i = await image(u, px: 120) { recent.append(i) } }
        return NowEntry(date: Date(), now: now, cover: cover, recent: recent)
    }
}

extension View {
    /// iOS 17 wants the widget background declared; iOS 16 takes a plain background.
    @ViewBuilder func widgetBackground(_ c: Color) -> some View {
        if #available(iOS 17.0, *) { containerBackground(for: .widget) { c } } else { padding().background(c) }
    }
}

/// Android's widget look: a near-black card, the cover, title and artist, and Previous / Play /
/// Next with the play button in saffron. The buttons work on iOS 17 and later; before that a tap
/// opens Aalap.
struct NowView: View {
    @Environment(\.widgetFamily) private var family
    let e: NowEntry
    private let accent = Color(red: 1, green: 0x8A / 255, blue: 0x3D / 255)
    private let card = Color(red: 0x0B / 255, green: 0x0B / 255, blue: 0x0E / 255)

    var body: some View {
        Group {
            if let n = e.now, !n.title.isEmpty {
                switch family {
                case .systemSmall: small(n)
                case .systemLarge: large(n)
                default: medium(n)
                }
            } else {
                VStack(spacing: 8) {
                    AalapMark().frame(width: 72, height: 72)
                    Text("Aalap").font(.headline).foregroundStyle(.white)
                    Text("Play something to see it here").font(.caption).multilineTextAlignment(.center).foregroundStyle(.white.opacity(0.6))
                }
            }
        }
        .widgetBackground(card)
        .widgetURL(URL(string: "aalap://now"))
    }

    private func art(_ img: UIImage?, _ size: CGFloat, corner: CGFloat = 12) -> some View {
        Group {
            if let img { Image(uiImage: img).resizable().scaledToFill() } else { Color.white.opacity(0.08).overlay(Image(systemName: "music.note").foregroundStyle(.white.opacity(0.5))) }
        }
        .frame(width: size, height: size).clipShape(RoundedRectangle(cornerRadius: corner, style: .continuous))
    }

    private func titles(_ n: SharedNowPlaying, big: Bool) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(n.title).font(big ? .headline : .subheadline.weight(.semibold)).foregroundStyle(.white).lineLimit(big ? 2 : 1)
            Text(n.artist).font(big ? .subheadline : .caption).foregroundStyle(.white.opacity(0.62)).lineLimit(1)
        }
    }

    /// Previous, play / pause (saffron circle) and next.
    @ViewBuilder private func controls(_ n: SharedNowPlaying, play: CGFloat) -> some View {
        HStack(spacing: play * 0.45) {
            if #available(iOS 17.0, *) {
                Button(intent: WidgetPreviousIntent()) { icon("backward.fill", play) }.buttonStyle(.plain).accessibilityLabel("Previous")
                playButton(n, size: play)
                Button(intent: WidgetNextIntent()) { icon("forward.fill", play) }.buttonStyle(.plain).accessibilityLabel("Next")
            } else {
                icon("backward.fill", play); playButton(n, size: play); icon("forward.fill", play)
            }
        }
    }

    private func icon(_ symbol: String, _ play: CGFloat) -> some View {
        Image(systemName: symbol).font(.system(size: play * 0.42, weight: .semibold)).foregroundStyle(.white)
            .frame(width: play * 0.8, height: play)
    }

    @ViewBuilder private func playButton(_ n: SharedNowPlaying, size: CGFloat) -> some View {
        let face = Image(systemName: n.isPlaying ? "pause.fill" : "play.fill")
            .font(.system(size: size * 0.42, weight: .bold)).foregroundStyle(.white)
            .frame(width: size, height: size).background(Circle().fill(accent))
        if #available(iOS 17.0, *) {
            Button(intent: WidgetPlayPauseIntent()) { face }.buttonStyle(.plain).accessibilityLabel(n.isPlaying ? "Pause" : "Play")
        } else {
            face
        }
    }

    private func small(_ n: SharedNowPlaying) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .top) {
                art(e.cover, 58)
                Spacer(minLength: 0)
                playButton(n, size: 36)
            }
            Spacer(minLength: 0)
            titles(n, big: false)
        }
    }

    private func medium(_ n: SharedNowPlaying) -> some View {
        HStack(spacing: 14) {
            art(e.cover, 118, corner: 14)
            VStack(alignment: .leading, spacing: 0) {
                Text(n.isPlaying ? "NOW PLAYING" : "PAUSED").font(.system(size: 10, weight: .bold)).tracking(1.2).foregroundStyle(accent)
                    .padding(.bottom, 4)
                titles(n, big: true)
                Spacer(minLength: 6)
                controls(n, play: 40)
            }
            Spacer(minLength: 0)
        }
    }

    private func large(_ n: SharedNowPlaying) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 14) {
                art(e.cover, 130, corner: 16)
                VStack(alignment: .leading, spacing: 0) {
                    Text(n.isPlaying ? "NOW PLAYING" : "PAUSED").font(.system(size: 10, weight: .bold)).tracking(1.2).foregroundStyle(accent)
                        .padding(.bottom, 4)
                    titles(n, big: true)
                    Spacer(minLength: 6)
                    controls(n, play: 44)
                }
            }
            .frame(height: 130)
            if !e.recent.isEmpty {
                Text("RECENTLY PLAYED").font(.system(size: 10, weight: .bold)).tracking(1.2).foregroundStyle(.white.opacity(0.55))
                HStack(spacing: 10) {
                    ForEach(Array(e.recent.prefix(4).enumerated()), id: \.offset) { _, i in art(i, 64, corner: 10) }
                }
            }
            Spacer(minLength: 0)
        }
    }
}

/// The Aalap mark (gold replay arc round a saffron play button), drawn in the icon's 108-unit grid.
struct AalapMark: View {
    var body: some View {
        Canvas { ctx, size in
            let u = size.width / 108
            func p(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: x * u, y: y * u) }
            let gold = Color(red: 1, green: 0.773, blue: 0.420)
            let st = StrokeStyle(lineWidth: 5 * u, lineCap: .round, lineJoin: .round)
            var arc = Path()
            arc.addArc(center: p(54, 54), radius: 23.3 * u, startAngle: .degrees(-30.96), endAngle: .degrees(19.98), clockwise: true)
            ctx.stroke(arc, with: .color(gold), style: st)
            var tip = Path(); tip.move(to: p(66, 30)); tip.addLine(to: p(74, 42)); tip.addLine(to: p(64, 48))
            ctx.stroke(tip, with: .color(gold), style: st)
            var play = Path(); play.move(to: p(48, 44)); play.addLine(to: p(64, 54)); play.addLine(to: p(48, 64)); play.closeSubpath()
            ctx.fill(play, with: .color(Color(red: 1, green: 0.541, blue: 0.239)))
        }
    }
}

@main
struct AalapWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "AalapNowPlaying", provider: NowProvider()) { NowView(e: $0) }
            .configurationDisplayName("Now playing")
            .description("The song Aalap is playing, with play, next and previous, and your latest songs.")
            .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}
