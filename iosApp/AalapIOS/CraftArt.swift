import SwiftUI

/// Hand-drawn Indian craft motifs for Aalap's cards, drawn the same way as Android's
/// `ui/components/CraftArt.kt` (same shapes, sizes and colours): rangoli, paisley, bandhani, mirror
/// work, block print, lotus, mandala, jaali, leheriya, kolam, warli, madhubani, phulkari, ajrak,
/// toran, patola and dhokra. Vectors, so they're crisp at any size; drawn once, nothing animates.
enum Craft {
    case rangoli, paisley, bandhani, mirror, block, lotus, mandala, jaali, leheriya
    case kolam, warli, madhubani, phulkari, ajrak, toran, patola, dhokra
}

extension Color {
    /// 0xAARRGGBB, as Android writes its colours.
    init(argb v: UInt32) {
        self.init(red: Double((v >> 16) & 0xFF) / 255, green: Double((v >> 8) & 0xFF) / 255, blue: Double(v & 0xFF) / 255)
    }
}

/// A mood on the Search page: Android's `Mood` (label, what it searches, colours, craft).
struct MoodTile: Identifiable {
    let label: String, query: String, top: UInt32, bottom: UInt32, craft: Craft
    var id: String { label }

    static let all: [MoodTile] = [
        MoodTile(label: "Energetic", query: "energetic hindi workout", top: 0xFFFF8A3D, bottom: 0xFFE0461B, craft: .leheriya),
        MoodTile(label: "Happy", query: "happy hindi songs", top: 0xFFFFC56B, bottom: 0xFFE08A00, craft: .rangoli),
        MoodTile(label: "Sad", query: "sad hindi songs", top: 0xFF5B7CFA, bottom: 0xFF2A3A8C, craft: .bandhani),
        MoodTile(label: "Heartbroken", query: "heartbreak hindi songs", top: 0xFF9B5DE5, bottom: 0xFF4B2A8C, craft: .madhubani),
        MoodTile(label: "Romantic", query: "romantic hindi songs", top: 0xFFE5397A, bottom: 0xFF8C1F4A, craft: .paisley),
        MoodTile(label: "Chill", query: "chill hindi lofi", top: 0xFF2BB3C0, bottom: 0xFF15606B, craft: .block),
        MoodTile(label: "Party", query: "bollywood party hits", top: 0xFFFF5E7E, bottom: 0xFFB8235A, craft: .mirror),
        MoodTile(label: "Devotional", query: "bhakti devotional songs", top: 0xFFFFB347, bottom: 0xFFB86E00, craft: .lotus),
        MoodTile(label: "Focus", query: "focus instrumental indian", top: 0xFF6E8B74, bottom: 0xFF2F4A36, craft: .jaali),
        MoodTile(label: "Road trip", query: "road trip hindi songs", top: 0xFF3BA55C, bottom: 0xFF1E5E33, craft: .toran),
        MoodTile(label: "Gym Freaks", query: "gym workout", top: 0xFFE53935, bottom: 0xFF5A0F0F, craft: .dhokra),
    ]

    /// Android's Explore tiles (`EXPLORE` in SearchExplore.kt), in the same order.
    static let explore: [MoodTile] = [
        MoodTile(label: "Podcasts", query: "Hindi podcast", top: 0xFF1E3264, bottom: 0xFF100B1C, craft: .lotus),
        MoodTile(label: "Bollywood", query: "Bollywood hits", top: 0xFFFF8A3D, bottom: 0xFFB8235A, craft: .mirror),
        MoodTile(label: "Punjabi", query: "Punjabi hits", top: 0xFFFFC56B, bottom: 0xFFE0661B, craft: .phulkari),
        MoodTile(label: "Gujarati", query: "Gujarati songs", top: 0xFFE5397A, bottom: 0xFF6C1238, craft: .ajrak),
        MoodTile(label: "Haryanvi", query: "Haryanvi songs", top: 0xFF3BA55C, bottom: 0xFF1E5E33, craft: .leheriya),
        MoodTile(label: "Tamil", query: "Tamil hits", top: 0xFF5B7CFA, bottom: 0xFF2A3A8C, craft: .kolam),
        MoodTile(label: "Telugu", query: "Telugu hits", top: 0xFF9B5DE5, bottom: 0xFF4B2A8C, craft: .rangoli),
        MoodTile(label: "90s Bollywood", query: "90s Bollywood", top: 0xFFE08A00, bottom: 0xFF7A2E0E, craft: .toran),
        MoodTile(label: "Ghazal and Sufi", query: "Sufi ghazal", top: 0xFF6E8B74, bottom: 0xFF2F4A36, craft: .paisley),
        MoodTile(label: "Indie India", query: "Indian indie", top: 0xFF2BB3C0, bottom: 0xFF15606B, craft: .warli),
        MoodTile(label: "Garba", query: "Garba songs", top: 0xFFFF5E7E, bottom: 0xFF8C1F4A, craft: .bandhani),
        MoodTile(label: "Lo-fi", query: "Hindi lofi", top: 0xFF3D6BE0, bottom: 0xFF1A2A6C, craft: .block),
        MoodTile(label: "Desi Hip-Hop", query: "Desi hip hop", top: 0xFF777777, bottom: 0xFF2A2140, craft: .patola),
        MoodTile(label: "International", query: "Top hits global", top: 0xFF2BB3C0, bottom: 0xFF3A1F6B, craft: .dhokra),
        MoodTile(label: "K-Pop", query: "K-pop", top: 0xFFE5397A, bottom: 0xFF3D6BE0, craft: .jaali),
        MoodTile(label: "New releases", query: "New releases India", top: 0xFFFF8A3D, bottom: 0xFF3A1F6B, craft: .mandala),
    ]
}

/// Motif colour for a card colour: a light tint of it (Android `craftInk`).
func craftInk(_ argb: UInt32) -> Color {
    let cream: (Double, Double, Double) = (1, 0.953, 0.878)
    func mix(_ c: UInt32, _ k: Double) -> Double { Double(c) / 255 * 0.28 + k * 0.72 }
    return Color(red: mix((argb >> 16) & 0xFF, cream.0), green: mix((argb >> 8) & 0xFF, cream.1), blue: mix(argb & 0xFF, cream.2))
}

/// [craft] on a card of [background]: the motif top-right, a soft shade low so the white title reads.
struct CraftCard: View {
    let craft: Craft
    let background: Color
    let ink: Color

    var body: some View {
        Canvas { ctx, size in
            ctx.fill(Path(CGRect(origin: .zero, size: size)), with: .color(background))
            ctx.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
                Gradient(stops: [.init(color: .clear, location: 0.45), .init(color: .black.opacity(0.32), location: 1)]),
                startPoint: .zero, endPoint: CGPoint(x: 0, y: size.height)))
            var c = ctx
            c.clip(to: Path(CGRect(x: size.width * 0.40, y: 0, width: size.width * 0.60, height: size.height * 0.62)))
            drawCraft(craft, in: &c, ink: ink.opacity(0.9), center: CGPoint(x: size.width * 0.74, y: size.height * 0.30),
                      radius: min(size.width, size.height) * 0.24)
        }
    }
}

// MARK: Drawing (a line-for-line port of CraftArt.kt)

private func rotated(_ ctx: GraphicsContext, _ deg: Double, _ pivot: CGPoint) -> GraphicsContext {
    var c = ctx
    c.translateBy(x: pivot.x, y: pivot.y)
    c.rotate(by: .degrees(deg))
    c.translateBy(x: -pivot.x, y: -pivot.y)
    return c
}

private func circle(_ c: CGPoint, _ r: CGFloat) -> Path { Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: r * 2, height: r * 2)) }

func drawCraft(_ craft: Craft, in ctx: inout GraphicsContext, ink: Color, center: CGPoint, radius: CGFloat) {
    let sw = radius * 0.06
    let line = StrokeStyle(lineWidth: sw, lineCap: .round)
    let cx = center.x, cy = center.y, r = radius
    switch craft {
    case .rangoli:
        ctx.stroke(circle(center, r), with: .color(ink), style: StrokeStyle(lineWidth: sw, dash: [sw * 1.5, sw * 3]))
        ctx.stroke(circle(center, r * 0.62), with: .color(ink), style: line)
        ctx.fill(circle(center, r * 0.22), with: .color(ink))
        for i in 0..<8 {
            var p = Path()
            p.move(to: CGPoint(x: cx, y: cy - r * 0.98)); p.addLine(to: CGPoint(x: cx + r * 0.2, y: cy - r * 0.62))
            p.addLine(to: CGPoint(x: cx, y: cy - r * 0.4)); p.addLine(to: CGPoint(x: cx - r * 0.2, y: cy - r * 0.62)); p.closeSubpath()
            rotated(ctx, Double(i) * 45, center).fill(p, with: .color(ink.opacity(i % 2 == 0 ? 1 : 0.6)))
        }
    case .paisley:
        func paisley(_ c: CGPoint, _ s: CGFloat, _ a: Double) {
            var p = Path()
            p.move(to: CGPoint(x: c.x, y: c.y + s))
            p.addCurve(to: CGPoint(x: c.x + s * 0.2, y: c.y - s * 1.1), control1: CGPoint(x: c.x - s * 1.3, y: c.y + s * 0.6), control2: CGPoint(x: c.x - s * 1.0, y: c.y - s * 1.2))
            p.addCurve(to: CGPoint(x: c.x + s * 0.2, y: c.y - s * 0.2), control1: CGPoint(x: c.x + s * 0.9, y: c.y - s * 1.0), control2: CGPoint(x: c.x + s * 0.8, y: c.y - s * 0.2))
            p.addCurve(to: CGPoint(x: c.x, y: c.y + s), control1: CGPoint(x: c.x - s * 0.2, y: c.y - s * 0.2), control2: CGPoint(x: c.x - s * 0.1, y: c.y + s * 0.5))
            let rc = rotated(ctx, a, c)
            rc.stroke(p, with: .color(ink), style: line)
            rc.fill(circle(CGPoint(x: c.x + s * 0.05, y: c.y - s * 0.55), s * 0.14), with: .color(ink))
        }
        paisley(center, r * 0.75, -20)
        paisley(CGPoint(x: cx - r * 1.1, y: cy + r * 0.5), r * 0.42, 25)
        ctx.fill(circle(CGPoint(x: cx + r * 0.9, y: cy + r * 0.9), sw * 1.4), with: .color(ink))
        ctx.fill(circle(CGPoint(x: cx + r * 1.15, y: cy + r * 0.65), sw), with: .color(ink))
    case .bandhani:
        let step = r * 0.34
        for row in -3...3 { for col in -3...3 where (row + col) % 2 == 0 {
            let o = CGPoint(x: cx + CGFloat(col) * step, y: cy + CGFloat(row) * step)
            if hypot(o.x - cx, o.y - cy) > r * 1.25 { continue }
            ctx.stroke(circle(o, step * 0.24), with: .color(ink), lineWidth: sw * 0.9)
            ctx.fill(circle(o, step * 0.07), with: .color(ink))
        } }
    case .mirror:
        let spots: [(CGFloat, CGFloat, CGFloat)] = [(0, 0, 0.42), (0.8, 0.55, 0.3), (-0.75, 0.6, 0.26), (0.55, -0.75, 0.22)]
        for (dx, dy, k) in spots {
            let c = CGPoint(x: cx + dx * r, y: cy + dy * r)
            ctx.stroke(circle(c, r * k), with: .color(ink), style: line)
            ctx.fill(circle(c, r * k * 0.55), with: .color(ink.opacity(0.55)))
            for j in 0..<10 {
                let a = Double(j) * 36 * .pi / 180
                ctx.fill(circle(CGPoint(x: c.x + r * k * 1.25 * cos(a), y: c.y + r * k * 1.25 * sin(a)), sw * 0.7), with: .color(ink))
            }
        }
    case .block:
        let step = r * 0.36
        for row in -3...3 {
            let y = cy + CGFloat(row) * step
            var p = Path(); var x = cx - r * 1.4
            p.move(to: CGPoint(x: x, y: y))
            while x < cx + r * 1.6 {
                p.addQuadCurve(to: CGPoint(x: x + step, y: y), control: CGPoint(x: x + step * 0.5, y: y - step * 0.45)); x += step
                p.addQuadCurve(to: CGPoint(x: x + step, y: y), control: CGPoint(x: x + step * 0.5, y: y + step * 0.45)); x += step
            }
            ctx.stroke(p, with: .color(ink), style: line)
        }
    case .lotus:
        let b = CGPoint(x: cx, y: cy + r * 0.55)
        func petal(_ a: Double, _ len: CGFloat, _ wid: CGFloat) {
            var p = Path()
            p.move(to: b)
            p.addCurve(to: CGPoint(x: b.x, y: b.y - len), control1: CGPoint(x: b.x - wid, y: b.y - len * 0.4), control2: CGPoint(x: b.x - wid * 0.4, y: b.y - len * 0.9))
            p.addCurve(to: b, control1: CGPoint(x: b.x + wid * 0.4, y: b.y - len * 0.9), control2: CGPoint(x: b.x + wid, y: b.y - len * 0.4))
            rotated(ctx, a, b).stroke(p, with: .color(ink), style: line)
        }
        petal(0, r * 1.2, r * 0.45); petal(-38, r * 1.0, r * 0.4); petal(38, r * 1.0, r * 0.4)
        petal(-70, r * 0.75, r * 0.3); petal(70, r * 0.75, r * 0.3)
        let f = CGPoint(x: cx, y: cy - r * 0.95)
        var flame = Path()
        flame.move(to: CGPoint(x: f.x, y: f.y - r * 0.35))
        flame.addCurve(to: CGPoint(x: f.x, y: f.y + r * 0.1), control1: CGPoint(x: f.x + r * 0.2, y: f.y - r * 0.1), control2: CGPoint(x: f.x + r * 0.12, y: f.y + r * 0.1))
        flame.addCurve(to: CGPoint(x: f.x, y: f.y - r * 0.35), control1: CGPoint(x: f.x - r * 0.12, y: f.y + r * 0.1), control2: CGPoint(x: f.x - r * 0.2, y: f.y - r * 0.1))
        ctx.fill(flame, with: .color(ink))
    case .mandala:
        drawMandala(in: &ctx, ink: ink, center: center, radius: r, sw: sw)
    case .jaali:
        let step = r * 0.42
        for row in -3...3 { for col in -3...3 {
            let o = CGPoint(x: cx + CGFloat(col) * step, y: cy + CGFloat(row) * step)
            if hypot(o.x - cx, o.y - cy) > r * 1.3 { continue }
            var d = Path()
            d.move(to: CGPoint(x: o.x, y: o.y - step * 0.5)); d.addLine(to: CGPoint(x: o.x + step * 0.5, y: o.y))
            d.addLine(to: CGPoint(x: o.x, y: o.y + step * 0.5)); d.addLine(to: CGPoint(x: o.x - step * 0.5, y: o.y)); d.closeSubpath()
            ctx.stroke(d, with: .color(ink), lineWidth: sw * 0.8)
            ctx.fill(circle(o, sw * 0.8), with: .color(ink))
        } }
    case .leheriya:
        // Rajasthani tie-dye: diagonal waves in alternating weights.
        for i in -6...6 {
            let off = CGFloat(i) * r * 0.28
            var p = Path()
            p.move(to: CGPoint(x: cx - r * 1.6 + off, y: cy + r * 1.4))
            var t: CGFloat = 0
            while t < 1 {
                let x = cx - r * 1.6 + off + t * r * 2.8, y = cy + r * 1.4 - t * r * 2.8
                p.addQuadCurve(to: CGPoint(x: x + r * 0.14, y: y - r * 0.14), control: CGPoint(x: x + r * 0.14, y: y - r * 0.02))
                t += 0.1
            }
            ctx.stroke(p, with: .color(ink.opacity(i % 2 == 0 ? 0.95 : 0.45)), style: StrokeStyle(lineWidth: sw * (i % 2 == 0 ? 1.2 : 0.8), lineCap: .round))
        }
    case .kolam:
        // Tamil kolam: a dot grid with a loop drawn around every dot.
        let step = r * 0.5
        for row in -2...2 { for col in -2...2 where abs(row) + abs(col) <= 3 {
            let o = CGPoint(x: cx + CGFloat(col) * step, y: cy + CGFloat(row) * step)
            ctx.fill(circle(o, sw * 0.9), with: .color(ink))
            let rr = Path(roundedRect: CGRect(x: o.x - step * 0.38, y: o.y - step * 0.38, width: step * 0.76, height: step * 0.76), cornerRadius: step * 0.3)
            rotated(ctx, 45, o).stroke(rr, with: .color(ink), lineWidth: sw * 0.8)
        } }
    case .warli:
        // Warli dancers in a ring.
        for i in 0..<7 {
            let a = (Double(i) * 360 / 7 - 90) * .pi / 180
            let o = CGPoint(x: cx + r * 0.85 * cos(a), y: cy + r * 0.85 * sin(a))
            let rc = rotated(ctx, Double(i) * 360 / 7, o)
            let u = r * 0.13
            rc.fill(circle(CGPoint(x: o.x, y: o.y - u * 1.5), u * 0.45), with: .color(ink))
            var t1 = Path(); t1.move(to: CGPoint(x: o.x - u * 0.6, y: o.y - u)); t1.addLine(to: CGPoint(x: o.x + u * 0.6, y: o.y - u)); t1.addLine(to: o); t1.closeSubpath()
            var t2 = Path(); t2.move(to: o); t2.addLine(to: CGPoint(x: o.x - u * 0.6, y: o.y + u)); t2.addLine(to: CGPoint(x: o.x + u * 0.6, y: o.y + u)); t2.closeSubpath()
            rc.fill(t1, with: .color(ink)); rc.fill(t2, with: .color(ink))
            var arms = Path()
            arms.move(to: CGPoint(x: o.x - u * 0.6, y: o.y - u)); arms.addLine(to: CGPoint(x: o.x - u * 1.3, y: o.y - u * 0.3))
            arms.move(to: CGPoint(x: o.x + u * 0.6, y: o.y - u)); arms.addLine(to: CGPoint(x: o.x + u * 1.3, y: o.y - u * 0.3))
            rc.stroke(arms, with: .color(ink), style: StrokeStyle(lineWidth: sw * 0.8, lineCap: .round))
        }
        ctx.stroke(circle(center, r * 0.18), with: .color(ink), style: line)
    case .madhubani:
        // Madhubani fish with scales and a double outline.
        var body = Path()
        body.move(to: CGPoint(x: cx - r, y: cy))
        body.addQuadCurve(to: CGPoint(x: cx + r * 0.6, y: cy), control: CGPoint(x: cx - r * 0.1, y: cy - r * 0.75))
        body.addQuadCurve(to: CGPoint(x: cx - r, y: cy), control: CGPoint(x: cx - r * 0.1, y: cy + r * 0.75))
        ctx.stroke(body, with: .color(ink), style: line)
        var tail = Path()
        tail.move(to: CGPoint(x: cx + r * 0.6, y: cy)); tail.addLine(to: CGPoint(x: cx + r, y: cy - r * 0.35)); tail.addLine(to: CGPoint(x: cx + r, y: cy + r * 0.35)); tail.closeSubpath()
        ctx.stroke(tail, with: .color(ink), style: line)
        ctx.fill(circle(CGPoint(x: cx - r * 0.7, y: cy - r * 0.05), r * 0.07), with: .color(ink))
        for k in 0..<4 {
            let x = cx - r * 0.45 + CGFloat(k) * r * 0.25
            // The left half of an ellipse (0.24r wide, 0.5r tall), bottom round to top, as Android's drawArc.
            var arc = Path()
            for s in 0...18 {
                let t = (90 + Double(s) * 10) * .pi / 180
                let p = CGPoint(x: x + r * 0.12 * cos(t), y: cy + r * 0.25 * sin(t))
                if s == 0 { arc.move(to: p) } else { arc.addLine(to: p) }
            }
            ctx.stroke(arc, with: .color(ink), lineWidth: sw * 0.8)
        }
    case .phulkari:
        // Punjabi phulkari: eight-point star flowers.
        let spots: [(CGFloat, CGFloat, CGFloat)] = [(0, 0, 0.5), (-0.9, 0.5, 0.3), (0.75, -0.75, 0.28), (0.8, 0.75, 0.24)]
        for (dx, dy, k) in spots {
            let c = CGPoint(x: cx + dx * r, y: cy + dy * r), sz = r * k
            let sq = Path(CGRect(x: c.x - sz / 2, y: c.y - sz / 2, width: sz, height: sz))
            ctx.stroke(sq, with: .color(ink), lineWidth: sw)
            rotated(ctx, 45, c).stroke(sq, with: .color(ink), lineWidth: sw)
            ctx.fill(circle(c, sz * 0.16), with: .color(ink))
        }
    case .ajrak:
        // Ajrak: four-petal stars in a tiled grid with borders.
        let step = r * 0.62
        for row in -1...1 { for col in -1...1 {
            let o = CGPoint(x: cx + CGFloat(col) * step, y: cy + CGFloat(row) * step)
            ctx.stroke(Path(CGRect(x: o.x - step / 2, y: o.y - step / 2, width: step, height: step)), with: .color(ink), lineWidth: sw * 0.6)
            for k in 0..<4 {
                var p = Path()
                p.move(to: o)
                p.addQuadCurve(to: CGPoint(x: o.x, y: o.y - step * 0.4), control: CGPoint(x: o.x + step * 0.16, y: o.y - step * 0.2))
                p.addQuadCurve(to: o, control: CGPoint(x: o.x - step * 0.16, y: o.y - step * 0.2))
                rotated(ctx, Double(k) * 90, o).fill(p, with: .color(ink))
            }
        } }
    case .toran:
        // Door toran: a string with hanging mango leaves and bells.
        let top = cy - r * 0.8
        var string = Path(); string.move(to: CGPoint(x: cx - r * 1.5, y: top)); string.addLine(to: CGPoint(x: cx + r * 1.5, y: top))
        ctx.stroke(string, with: .color(ink), lineWidth: sw)
        for k in -4...4 {
            let x = cx + CGFloat(k) * r * 0.34
            if k % 2 == 0 {
                var leaf = Path()
                leaf.move(to: CGPoint(x: x, y: top))
                leaf.addQuadCurve(to: CGPoint(x: x, y: top + r * 0.9), control: CGPoint(x: x + r * 0.16, y: top + r * 0.5))
                leaf.addQuadCurve(to: CGPoint(x: x, y: top), control: CGPoint(x: x - r * 0.16, y: top + r * 0.5))
                ctx.stroke(leaf, with: .color(ink), style: line)
            } else {
                var cord = Path(); cord.move(to: CGPoint(x: x, y: top)); cord.addLine(to: CGPoint(x: x, y: top + r * 0.4))
                ctx.stroke(cord, with: .color(ink), lineWidth: sw * 0.7)
                ctx.fill(circle(CGPoint(x: x, y: top + r * 0.5), r * 0.08), with: .color(ink))
            }
        }
    case .patola:
        // Patola ikat: nested stepped diamonds.
        for k in 1...4 {
            let d = r * 0.28 * CGFloat(k)
            var p = Path()
            p.move(to: CGPoint(x: cx, y: cy - d)); p.addLine(to: CGPoint(x: cx + d, y: cy)); p.addLine(to: CGPoint(x: cx, y: cy + d)); p.addLine(to: CGPoint(x: cx - d, y: cy)); p.closeSubpath()
            ctx.stroke(p, with: .color(ink.opacity(k % 2 == 0 ? 1 : 0.55)), lineWidth: sw * (k % 2 == 0 ? 1.3 : 0.9))
        }
        ctx.fill(circle(center, r * 0.08), with: .color(ink))
    case .dhokra:
        // Dhokra sun: spiral centre with wavy rays.
        var spiral = Path(); var a = 0.0; var first = true
        while a < 6 * .pi {
            let rr = r * 0.06 + r * 0.07 * CGFloat(a / (2 * .pi))
            let p = CGPoint(x: cx + rr * cos(a), y: cy + rr * sin(a))
            if first { spiral.move(to: p); first = false } else { spiral.addLine(to: p) }
            a += 0.2
        }
        ctx.stroke(spiral, with: .color(ink), style: line)
        ctx.stroke(circle(center, r * 0.5), with: .color(ink), style: line)
        for k in 0..<12 {
            var ray = Path()
            ray.move(to: CGPoint(x: cx, y: cy - r * 0.58))
            ray.addQuadCurve(to: CGPoint(x: cx, y: cy - r * 0.9), control: CGPoint(x: cx + r * 0.1, y: cy - r * 0.75))
            ray.addQuadCurve(to: CGPoint(x: cx, y: cy - r * 1.12), control: CGPoint(x: cx - r * 0.1, y: cy - r * 1.02))
            rotated(ctx, Double(k) * 30, center).stroke(ray, with: .color(ink), style: StrokeStyle(lineWidth: sw * 0.9, lineCap: .round))
        }
    }
}

/// A marigold mandala: dotted rings, petals and leaves (Android `drawMandala`).
func drawMandala(in ctx: inout GraphicsContext, ink: Color, center: CGPoint, radius r: CGFloat, sw: CGFloat, accent: Color? = nil) {
    let cx = center.x, cy = center.y
    let dash = StrokeStyle(lineWidth: sw, dash: [sw * 1.2, sw * 3.2])
    ctx.stroke(circle(center, r), with: .color(ink), style: dash)
    ctx.stroke(circle(center, r * 0.84), with: .color(ink), lineWidth: sw)
    ctx.stroke(circle(center, r * 0.6), with: .color(ink), style: StrokeStyle(lineWidth: sw * 0.9, dash: [sw * 1.2, sw * 3.2]))
    ctx.stroke(circle(center, r * 0.38), with: .color(ink), lineWidth: sw)
    ctx.fill(circle(center, r * 0.14), with: .color(ink))
    for i in 0..<12 {
        var p = Path()
        p.move(to: CGPoint(x: cx, y: cy - r * 0.82))
        p.addCurve(to: CGPoint(x: cx, y: cy - r * 0.42), control1: CGPoint(x: cx + r * 0.14, y: cy - r * 0.66), control2: CGPoint(x: cx + r * 0.14, y: cy - r * 0.5))
        p.addCurve(to: CGPoint(x: cx, y: cy - r * 0.82), control1: CGPoint(x: cx - r * 0.14, y: cy - r * 0.5), control2: CGPoint(x: cx - r * 0.14, y: cy - r * 0.66))
        rotated(ctx, Double(i) * 30, center).stroke(p, with: .color(ink), lineWidth: sw)
    }
    for i in 0..<8 {
        var p = Path()
        p.move(to: CGPoint(x: cx, y: cy - r * 0.56))
        p.addCurve(to: CGPoint(x: cx, y: cy - r * 0.38), control1: CGPoint(x: cx + r * 0.08, y: cy - r * 0.48), control2: CGPoint(x: cx + r * 0.08, y: cy - r * 0.42))
        p.addCurve(to: CGPoint(x: cx, y: cy - r * 0.56), control1: CGPoint(x: cx - r * 0.08, y: cy - r * 0.42), control2: CGPoint(x: cx - r * 0.08, y: cy - r * 0.48))
        rotated(ctx, Double(i) * 45 + 22.5, center).fill(p, with: .color(accent ?? ink))
    }
}

/// A tile on the Search page: the craft card with its title bottom-left, as on Android.
struct CraftTile: View {
    let tile: MoodTile
    var titleSize: CGFloat = 15

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            CraftCard(craft: tile.craft, background: Color(argb: tile.bottom), ink: craftInk(tile.top))
            Text(tile.label).font(.system(size: titleSize, weight: .bold)).foregroundStyle(.white)
                .lineLimit(1).minimumScaleFactor(0.8).padding(12)
        }
    }
}
