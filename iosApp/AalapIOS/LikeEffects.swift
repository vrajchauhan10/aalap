import SwiftUI

/// Liking a song, as on Android (`ui/components/LikeAnimations.kt`): marigold petals fall over the
/// whole app, the mini player gets its own petal rain with a gold border drawing itself round it,
/// the heart fills left to right with a small pop, and a double tap on the cover blooms a big heart.
/// Each draws only while it plays (about 2-3 s); nothing runs between likes.
@MainActor
final class LikeCelebration: ObservableObject {
    static let shared = LikeCelebration()
    /// When the last shower started (nil: none yet).
    @Published private(set) var showerAt: Date?
    /// When the playing song was last liked: the mini player's rain.
    @Published private(set) var barAt: Date?
    /// The song playing now (set by the player): liking it also rains through the mini player.
    var playingId: String?

    func burst(playingSong: Bool) {
        showerAt = Date()
        if playingSong { barAt = Date() }
    }
}

private let petalColors: [Color] = [
    Color(argb: 0xFFFF8A1F), Color(argb: 0xFFFFB627), Color(argb: 0xFFFFC56B), Color(argb: 0xFFE8650F), Color(argb: 0xFFFFD27A), Color(argb: 0xFFE5397A),
]

/// Same numbers every frame of one shower: a small seeded generator.
private struct Seeded {
    var s: UInt64
    mutating func next() -> Double { s = s &* 6364136223846793005 &+ 1442695040888963407; return Double(s >> 33) / Double(1 << 31) }
}

/// One marigold petal: a rounded teardrop with a darker vein.
private func drawPetal(_ ctx: GraphicsContext, at c: CGPoint, size: CGFloat, color: Color, degrees: Double, alpha: Double) {
    var g = ctx
    g.translateBy(x: c.x, y: c.y); g.rotate(by: .degrees(degrees)); g.opacity = alpha
    let w = size * 0.62
    var p = Path()
    p.move(to: CGPoint(x: 0, y: -size / 2))
    p.addCurve(to: CGPoint(x: 0, y: size / 2), control1: CGPoint(x: w, y: -size * 0.3), control2: CGPoint(x: w * 0.7, y: size * 0.45))
    p.addCurve(to: CGPoint(x: 0, y: -size / 2), control1: CGPoint(x: -w * 0.7, y: size * 0.45), control2: CGPoint(x: -w, y: -size * 0.3))
    g.fill(p, with: .color(color))
    var vein = Path(); vein.move(to: CGPoint(x: 0, y: -size * 0.32)); vein.addLine(to: CGPoint(x: 0, y: size * 0.38))
    g.stroke(vein, with: .color(Color(argb: 0xFFB8420A).opacity(0.45)), lineWidth: size * 0.07)
}

/// Petals falling from the top of the screen to the bottom, swaying and turning like a shaadi
/// welcome. Sits over the whole app, never takes touches, and draws nothing when idle.
struct PetalShower: View {
    @ObservedObject private var like = LikeCelebration.shared
    @State private var running = false
    private let length = 3.6

    var body: some View {
        GeometryReader { geo in
            if running, let start = like.showerAt {
                TimelineView(.animation) { tl in
                    Canvas { ctx, size in
                        var r = Seeded(s: UInt64(start.timeIntervalSince1970 * 1000))
                        let now = tl.date.timeIntervalSince(start)
                        for i in 0..<36 {
                            let x = r.next() * size.width, sz = 10 + r.next() * 8, sway = 10 + r.next() * 22
                            let swayRate = 4 + r.next() * 4, spin0 = r.next() * 360, spin = 240 + r.next() * 420
                            let color = petalColors[i % 9 == 8 ? 5 : Int(r.next() * 5) % 5]
                            let delay = r.next() * 0.65, dur = 2.0 + r.next() * 0.9, drift = (r.next() - 0.5) * 80
                            let t = (now - delay) / dur
                            if t <= 0 || t >= 1 { continue }
                            let fall = t < 0.2 ? t * t * 2.5 : t - 0.1
                            let y = -sz * 2 + fall / 0.9 * (size.height + sz * 4)
                            let px = x + drift * t + sin(t * swayRate * 3.14) * sway
                            let a = t < 0.8 ? 1 : max(0, (1 - t) / 0.2)
                            drawPetal(ctx, at: CGPoint(x: px, y: y), size: sz, color: color, degrees: spin0 + spin * t, alpha: a)
                        }
                    }
                }
                .frame(width: geo.size.width, height: geo.size.height)
            }
        }
        .allowsHitTesting(false)
        .ignoresSafeArea()
        .task(id: like.showerAt) {
            guard like.showerAt != nil else { return }
            running = true
            try? await Task.sleep(nanoseconds: UInt64(length * 1_000_000_000))
            running = false
        }
    }
}

/// The mini player's like moment: petals rain down through the bar, the shower sweeping left to
/// right, while a light gold border draws itself round the bar the same way (2 s).
struct BarCelebration: View {
    let corner: CGFloat
    @ObservedObject private var like = LikeCelebration.shared
    @State private var running = false

    var body: some View {
        Group {
            if running, let start = like.barAt {
                TimelineView(.animation) { tl in
                    Canvas { ctx, size in
                        let t = tl.date.timeIntervalSince(start) / 2.0
                        if t >= 1 { return }
                        let w = size.width, h = size.height
                        let fade = t < 0.7 ? 1 : max(0, (1 - t) / 0.3)
                        let reveal = min(1, t / 0.5)
                        var border = ctx
                        border.clip(to: Path(CGRect(x: 0, y: 0, width: w * reveal, height: h)))
                        border.stroke(Path(roundedRect: CGRect(x: 1, y: 1, width: w - 2, height: h - 2), cornerRadius: corner - 1),
                                      with: .color(Color(argb: 0xFFFFD27A).opacity(0.95 * fade)), lineWidth: 2)
                        var r = Seeded(s: UInt64(start.timeIntervalSince1970 * 1000) ^ 0x5bd1e995)
                        for i in 0..<56 {
                            let x = r.next(), startAt = x * 0.3 + r.next() * 0.38, fall = 0.2 + r.next() * 0.14
                            let scale = 0.6 + r.next() * 0.6
                            let color = petalColors[Int(r.next() * 10) == 0 ? 5 : Int(r.next() * 5) % 5]
                            let spin = r.next() * 360
                            let local = (t - startAt) / fall
                            if local <= 0 || local >= 1 { continue }
                            let y = -9 + local * (h + 18)
                            let px = w * x + sin(local * 5 + Double(i)) * 3
                            drawPetal(ctx, at: CGPoint(x: px, y: y), size: 9 * scale, color: color, degrees: spin + local * 280,
                                      alpha: local < 0.8 ? 1 : (1 - local) / 0.2)
                        }
                    }
                }
            }
        }
        .allowsHitTesting(false)
        .clipShape(RoundedRectangle(cornerRadius: corner, style: .continuous))
        .task(id: like.barAt) {
            guard like.barAt != nil else { return }
            running = true
            try? await Task.sleep(nanoseconds: 2_100_000_000)
            running = false
        }
    }
}

/// A like button that fills with saffron from left to right when liked (and empties right to
/// left when unliked), with a small pop at the end. Already-liked songs show filled at once.
struct LikeFillHeart: View {
    let liked: Bool
    var size: CGFloat = 24
    var outline: Color = .primary
    @State private var fill: CGFloat = 0
    @State private var pop: CGFloat = 1
    @State private var ready = false

    var body: some View {
        ZStack {
            Image(systemName: "heart").font(.system(size: size)).foregroundStyle(outline)
                .mask(alignment: .trailing) { GeometryReader { g in Rectangle().frame(width: g.size.width * (1 - fill)).frame(maxWidth: .infinity, alignment: .trailing) } }
            Image(systemName: "heart.fill").font(.system(size: size)).foregroundStyle(Theme.accent)
                .mask(alignment: .leading) { GeometryReader { g in Rectangle().frame(width: g.size.width * fill) } }
        }
        .scaleEffect(pop)
        .onAppear { fill = liked ? 1 : 0; ready = true }
        .onChange(of: liked) { now in
            guard ready else { fill = now ? 1 : 0; return }
            if now {
                withAnimation(.easeOut(duration: 0.14)) { pop = 0.86 }
                withAnimation(.spring(response: 0.35, dampingFraction: 0.4).delay(0.14)) { pop = 1 }
                withAnimation(.easeInOut(duration: 0.52)) { fill = 1 }
            } else {
                withAnimation(.easeInOut(duration: 0.32)) { fill = 0 }
            }
        }
    }
}

/// Double tap on the cover: a big saffron heart pops where you tapped, with a ring spreading out
/// and a few sparks (1.1 s). Set [at] and [start] to play it.
struct HeartBloomLayer: View {
    let at: CGPoint?
    let start: Date?

    var body: some View {
        if let at, let start, Date().timeIntervalSince(start) < 1.2 {
            TimelineView(.animation) { tl in
                Canvas { ctx, _ in
                    let t = tl.date.timeIntervalSince(start) / 1.1
                    if t >= 1 { return }
                    let big: CGFloat = 96
                    let s: CGFloat = t < 0.18 ? t / 0.18 * 1.2 : t < 0.3 ? 1.2 - (t - 0.18) / 0.12 * 0.25 : t < 0.36 ? 0.95 + (t - 0.3) / 0.06 * 0.05 : 1
                    let alpha = t < 0.7 ? 1 : max(0, (1 - t) / 0.3)
                    let lift = t < 0.7 ? 0 : (t - 0.7) / 0.3 * 24
                    if t < 0.6 {
                        let r = t / 0.6, rad = big * (0.3 + r * 0.9)
                        ctx.stroke(Path(ellipseIn: CGRect(x: at.x - rad, y: at.y - rad, width: rad * 2, height: rad * 2)),
                                   with: .color(Color(argb: 0xFFFF8A3D).opacity(1 - r)), lineWidth: 4 * (1 - r) + 1)
                    }
                    if t >= 0.08 && t <= 0.6 {
                        let r = (t - 0.08) / 0.52
                        for i in 0..<10 {
                            let a = Double(i) / 10 * 6.283, d = big * (0.4 + r * 0.7), rad = 4 * (1 - r * 0.6)
                            let c = CGPoint(x: at.x + cos(a) * d, y: at.y + sin(a) * d)
                            ctx.fill(Path(ellipseIn: CGRect(x: c.x - rad, y: c.y - rad, width: rad * 2, height: rad * 2)),
                                     with: .color((i % 2 == 0 ? Color(argb: 0xFFFFC56B) : Color(argb: 0xFFFFE0B2)).opacity(1 - r)))
                        }
                    }
                    var heart = ctx
                    heart.opacity = alpha
                    let side = big * s
                    if let img = ctx.resolveSymbol(id: 0) {
                        heart.draw(img, in: CGRect(x: at.x - side / 2, y: at.y - lift - side / 2, width: side, height: side))
                    }
                } symbols: {
                    Image(systemName: "heart.fill").resizable().scaledToFit().foregroundStyle(Color(argb: 0xFFFF8A3D)).tag(0)
                }
            }
            .allowsHitTesting(false)
        }
    }
}

/// The double-tap jump's feedback (Android's `SeekRipple`, like YouTube's): a soft wash over the
/// tapped side, three arrows lighting up in turn and "10 seconds" (20, 30… as taps add up).
@MainActor
final class SeekRippleState: ObservableObject {
    @Published private(set) var forward = true
    @Published private(set) var seconds = 0
    @Published private(set) var shownAt: Date?
    private var hide: Task<Void, Never>?

    func tap(forward: Bool) {
        seconds = (self.forward == forward && shownAt != nil) ? seconds + 10 : 10
        self.forward = forward
        shownAt = Date()
        hide?.cancel()
        hide = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 950_000_000)
            guard !Task.isCancelled else { return }
            self?.shownAt = nil
            self?.seconds = 0
        }
    }
}

struct SeekRipple: View {
    @ObservedObject var state: SeekRippleState

    var body: some View {
        GeometryReader { g in
            if let start = state.shownAt {
                TimelineView(.animation) { tl in
                    let t = tl.date.timeIntervalSince(start)
                    let wave = min(1, t / 0.45), arrows = min(3, t / 0.2)
                    let alpha = t < 0.7 ? 1 : max(0, 1 - (t - 0.7) / 0.25)
                    let right = state.forward
                    VStack(spacing: 6) {
                        HStack(spacing: 1) {
                            ForEach(0..<3, id: \.self) { i in
                                let k = Double(right ? i : 2 - i)
                                Image(systemName: right ? "arrowtriangle.right.fill" : "arrowtriangle.left.fill")
                                    .font(.system(size: 13)).foregroundStyle(.white.opacity(0.35 + 0.65 * min(1, max(0, arrows - k))))
                            }
                        }
                        Text("\(state.seconds) seconds").font(.system(size: 13, weight: .semibold)).foregroundStyle(.white)
                    }
                    .frame(width: g.size.width * 0.36, height: g.size.height)
                    .background(
                        HalfPill(right: right).fill(Color.black.opacity(0.38))
                            .overlay(HalfPill(right: right).fill(Color.white.opacity(0.16 * (1 - wave))))
                    )
                    .opacity(alpha)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: right ? .trailing : .leading)
                }
            }
        }
        .allowsHitTesting(false)
    }
}

/// A pill rounded only on the side facing the middle of the cover (iOS 16 has no uneven corners).
private struct HalfPill: Shape {
    let right: Bool
    func path(in r: CGRect) -> Path {
        let rad = min(r.height / 2, r.width)
        var p = Path()
        if right {
            p.move(to: CGPoint(x: r.maxX, y: r.minY))
            p.addLine(to: CGPoint(x: r.minX + rad, y: r.minY))
            p.addQuadCurve(to: CGPoint(x: r.minX, y: r.midY), control: CGPoint(x: r.minX, y: r.minY))
            p.addQuadCurve(to: CGPoint(x: r.minX + rad, y: r.maxY), control: CGPoint(x: r.minX, y: r.maxY))
            p.addLine(to: CGPoint(x: r.maxX, y: r.maxY))
        } else {
            p.move(to: CGPoint(x: r.minX, y: r.minY))
            p.addLine(to: CGPoint(x: r.maxX - rad, y: r.minY))
            p.addQuadCurve(to: CGPoint(x: r.maxX, y: r.midY), control: CGPoint(x: r.maxX, y: r.minY))
            p.addQuadCurve(to: CGPoint(x: r.maxX - rad, y: r.maxY), control: CGPoint(x: r.maxX, y: r.maxY))
            p.addLine(to: CGPoint(x: r.minX, y: r.maxY))
        }
        p.closeSubpath()
        return p
    }
}
