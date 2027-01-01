import SwiftUI
import CoreImage
import AVFoundation
import AalapShared

@main
struct AalapApp: App {
    @StateObject private var session = Session()
    // The app's one player, made as the app starts (also when iOS starts it in the background for
    // a widget button, before any screen exists).
    @StateObject private var player = Player.shared
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var settings = Settings.shared

    init() {
        // The shared engine's storage: settings in UserDefaults, learning data in an sqlite3 file.
        AppleSetupKt.installAppleDefaults(userId: "local")
        WidgetActions.handler = { action in
            let p = Player.shared
            switch action {
            case "next": p.next()
            case "previous": p.previous()
            default: p.toggle()
            }
        }
        // Music: keeps playing when the phone is locked or the silent switch is on.
        // (Not in the silent check: it must never take the sound from a call or meeting.)
        if !PlaybackCheck.muted {
            try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default, policy: .longFormAudio)
        }
    }

    var body: some Scene {
        WindowGroup {
            Group {
                if session.ready {
                    RootView()
                } else {
                    WelcomeView()
                }
            }
            // The launch logo stays a moment, then grows slightly and fades into the app, as
            // Android's splash hands over (the launch screen itself can't animate).
            .overlay { LaunchHandoff() }
            .environmentObject(session)
            .environmentObject(player)
            .onAppear { _ = Settings.shared; PlaybackCheck.runIfAsked() }
            .preferredColorScheme(settings.colorScheme)
            .tint(Theme.accent)
        }
        .onChange(of: scenePhase) { phase in
            // The progress ticker only runs while the app is on screen (battery).
            player.setScreenVisible(phase == .active)
            if phase == .background { player.saveState() }
            if phase == .active { TrainerRunner.shared.appOpened(); PosterRotation.shared.back() }
            if phase == .background { TrainerRunner.shared.appLeft(); PosterRotation.shared.left() }
        }
    }
}

/// The same palettes as Android: deep indigo (dark) and warm cream (light). Colors adapt to the
/// current appearance, which Settings → Theme forces or leaves to the phone.
enum Theme {
    private static func dynamic(dark: UInt32, light: UInt32, darkAlpha: CGFloat = 1, lightAlpha: CGFloat = 1) -> Color {
        func ui(_ v: UInt32, _ a: CGFloat) -> UIColor {
            UIColor(red: CGFloat((v >> 16) & 0xFF) / 255, green: CGFloat((v >> 8) & 0xFF) / 255, blue: CGFloat(v & 0xFF) / 255, alpha: a)
        }
        return Color(UIColor { $0.userInterfaceStyle == .dark ? ui(dark, darkAlpha) : ui(light, lightAlpha) })
    }
    // The same colours as Android (`ui/theme/Color.kt`), so both phones look alike.
    static let background = dynamic(dark: 0x100B1C, light: 0xFFF8F1)
    static let surface = dynamic(dark: 0x1C1530, light: 0xFFFFFF)
    static let surfaceHigh = dynamic(dark: 0x2A2140, light: 0xF3E6D9)
    static let text = dynamic(dark: 0xFFFFFF, light: 0x1A1226)
    static let muted = dynamic(dark: 0xB8AFC9, light: 0x6E6280)
    static let hairline = dynamic(dark: 0xFFFFFF, light: 0x1A1226, darkAlpha: 0.13, lightAlpha: 0.10)
    static let accent = dynamic(dark: 0xFF8A3D, light: 0xD9600F)
    /// The chosen tab's orange, as Android's Liquid Glass tab bar (a deeper one on cream).
    static let tabOrange = dynamic(dark: 0xF2914A, light: 0xD0601A)
    static let gold = dynamic(dark: 0xFFC56B, light: 0xB86E00)
}

/// The screen behind everything: the theme colour with a soft saffron glow at the top, so the
/// frosted glass on cards and bars has a little colour to pick up (on a flat colour, glass looks
/// like plain grey). Drawn once, no animation.
struct Backdrop: View {
    @ObservedObject private var tint = CoverTint.shared

    var body: some View {
        ZStack {
            Theme.background
            // The playing song's colour (saffron before any song), drifting over a second between songs.
            RadialGradient(colors: [(tint.color ?? Theme.accent).opacity(0.24), .clear], center: .topLeading, startRadius: 0, endRadius: 420)
                .animation(.easeInOut(duration: 1.2), value: tint.color)
            RadialGradient(colors: [Theme.gold.opacity(0.10), .clear], center: .topTrailing, startRadius: 0, endRadius: 320)
        }
        .ignoresSafeArea()
    }
}

/// Android's opening animation (`splash_animated.xml`), drawn the same way: the saffron play
/// button fades up and settles while the gold replay arc draws itself round it, then the arrow
/// tip appears (0.9 s), with "crafted by V" underneath (Android's splash branding picture). Then
/// the mark eases back a touch as the whole screen fades into the app, as on Android. The iPhone's
/// launch screen is just the colour, so the animation starts from the same empty screen.
struct LaunchHandoff: View {
    @State private var start = Date()
    @State private var leaving = false
    @State private var removed = false

    var body: some View {
        if !removed {
            ZStack {
                Color("LaunchBackground")
                TimelineView(.animation(paused: leaving)) { tl in
                    AnimatedMark(ms: tl.date.timeIntervalSince(start) * 1000)
                        .frame(width: 240, height: 240)
                }
                .scaleEffect(leaving ? 0.92 : 1)
                .opacity(leaving ? 0 : 1)
                VStack {
                    Spacer()
                    Image("SplashSignature").padding(.bottom, 44)
                }
            }
            .ignoresSafeArea()
            .opacity(leaving ? 0 : 1)
            .allowsHitTesting(!leaving)
            .onAppear { start = Date() }
            .task {
                // Android keeps its splash until the mark has played (850 ms), then fades out.
                try? await Task.sleep(nanoseconds: 900_000_000)
                withAnimation(.easeOut(duration: 0.3).delay(0.06)) { leaving = true }
                try? await Task.sleep(nanoseconds: 420_000_000)
                removed = true
            }
        }
    }
}

/// The Aalap mark at [ms] into Android's animation, in the icon's own 108-unit grid.
private struct AnimatedMark: View {
    let ms: Double

    /// Android's decelerate_cubic: quick at first, settling gently.
    private func ease(_ t: Double) -> Double { let c = min(1, max(0, t)); return 1 - pow(1 - c, 3) }
    private func lin(_ t: Double) -> Double { min(1, max(0, t)) }

    var body: some View {
        Canvas { ctx, size in
            let u = size.width / 108
            func p(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: x * u, y: y * u) }
            let gold = Color(red: 1, green: 0.773, blue: 0.420), saffron = Color(red: 1, green: 0.541, blue: 0.239)
            let stroke = StrokeStyle(lineWidth: 5 * u, lineCap: .round, lineJoin: .round)
            // The replay arc (M74,42 A23.3 … 76,62: centre 54,54), drawn from its lower end back round.
            let drawn = ease((ms - 120) / 560)
            if drawn > 0 {
                var arc = Path()
                arc.addArc(center: p(54, 54), radius: 23.3 * u, startAngle: .degrees(-30.96), endAngle: .degrees(19.98), clockwise: true)
                ctx.stroke(arc.trimmedPath(from: 1 - drawn, to: 1), with: .color(gold), style: stroke)
            }
            // The arrow tip.
            let tip = lin((ms - 560) / 200)
            if tip > 0 {
                var arrow = Path()
                arrow.move(to: p(66, 30)); arrow.addLine(to: p(74, 42)); arrow.addLine(to: p(64, 48))
                ctx.stroke(arrow, with: .color(gold.opacity(tip)), style: stroke)
            }
            // The play button: fades in and grows from 82 % about its centre.
            let shown = lin(ms / 360), grow = 0.82 + 0.18 * ease(ms / 520)
            if shown > 0 {
                var play = Path()
                play.move(to: p(48, 44)); play.addLine(to: p(64, 54)); play.addLine(to: p(48, 64)); play.closeSubpath()
                var g = ctx
                let c = p(54.7, 54)
                g.translateBy(x: c.x, y: c.y); g.scaleBy(x: grow, y: grow); g.translateBy(x: -c.x, y: -c.y)
                g.fill(play, with: .color(saffron.opacity(shown)))
                g.stroke(play, with: .color(saffron.opacity(shown)), style: StrokeStyle(lineWidth: 2 * u, lineJoin: .round))
            }
        }
    }
}

/// The page's backdrop for a bar that stays pinned at the top (Search's box): the same glow,
/// lined up with the one behind the whole page so the strip doesn't show as a box of its own.
struct PinnedBackdrop: View {
    var body: some View {
        GeometryReader { g in
            let f = g.frame(in: .global)
            Backdrop()
                .frame(width: UIScreen.main.bounds.width, height: UIScreen.main.bounds.height)
                .offset(x: -f.minX, y: -f.minY)
        }
        .clipped()
    }
}

/// The colour of the song that's playing, for the pages' glow (as on Android). Worked out once per
/// song from a tiny copy of its cover (the average colour), kept a third saffron so it still feels
/// like Aalap. Nothing runs between songs.
@MainActor
final class CoverTint: ObservableObject {
    static let shared = CoverTint()
    @Published private(set) var color: Color?
    private var lastURL = ""
    private let context = CIContext(options: [.workingColorSpace: NSNull()])

    func update(_ url: String) {
        guard url != lastURL, let u = URL(string: url) else { return }
        lastURL = url
        _ = u
        Task.detached(priority: .utility) { [context] in
            // The small cached copy (the mini player's): no extra download.
            guard let small = await CoverCache.shared.image(url, px: 150), let cg = small.cgImage else { return }
            let img = CIImage(cgImage: cg)
            guard
                  let avg = CIFilter(name: "CIAreaAverage", parameters: [kCIInputImageKey: img, kCIInputExtentKey: CIVector(cgRect: img.extent)])?.outputImage
            else { return }
            var px = [UInt8](repeating: 0, count: 4)
            context.render(avg, toBitmap: &px, rowBytes: 4, bounds: CGRect(x: 0, y: 0, width: 1, height: 1), format: .RGBA8, colorSpace: nil)
            // A third saffron (255, 138, 61), and lifted a little so dark covers still glow.
            func mix(_ c: UInt8, _ s: Double) -> Double { min(1, (Double(c) / 255 * 0.67 + s / 255 * 0.33) * 1.25) }
            let c = Color(red: mix(px[0], 255), green: mix(px[1], 138), blue: mix(px[2], 61))
            await MainActor.run { if self.lastURL == url { self.color = c } }
        }
    }
}

/// A list row's background in the glass look: frosted, so the backdrop's glow shows through.
struct GlassRow: View {
    var body: some View { Rectangle().fill(.ultraThinMaterial) }
}

extension View {
    /// The glass, minimal look: the iPhone's own Liquid Glass on iOS 26, frosted blur before it,
    /// with only a hairline edge instead of solid card colours.
    @ViewBuilder
    func glass<S: Shape>(_ shape: S, interactive: Bool = false) -> some View {
        if #available(iOS 26, *) {
            self.glassEffect(interactive ? .regular.interactive() : .regular, in: shape)
        } else {
            self.background(.ultraThinMaterial, in: shape)
                .overlay(shape.stroke(Theme.hairline, lineWidth: 0.5))
        }
    }

    /// A saffron-tinted glass for the one main action on a screen (Continue, Start listening).
    @ViewBuilder
    func glassAccent<S: Shape>(_ shape: S) -> some View {
        if #available(iOS 26, *) {
            self.glassEffect(.regular.tint(Theme.accent).interactive(), in: shape)
        } else {
            self.background(LinearGradient(colors: [Theme.accent, Theme.gold], startPoint: .leading, endPoint: .trailing), in: shape)
        }
    }
}

/// Login state: the Spotify cookie lives in the Keychain and is handed to the shared core.
@MainActor
final class Session: ObservableObject {
    @Published private(set) var ready: Bool
    @Published private(set) var loggedIn: Bool
    @Published var userName: String?
    /// Your Aalap account from the Welcome page (it stays on this phone), as on Android.
    @Published private(set) var aalapName: String
    @Published private(set) var aalapEmail: String
    @Published private(set) var youTubeSignedIn: Bool

    private static let skippedKey = "aalap.skippedLogin"

    init() {
        let cookie = Keychain.read("sp_dc") ?? ""
        AalapCore.shared.setSpotifyCookie(cookie: cookie)
        loggedIn = !cookie.isEmpty
        ready = !cookie.isEmpty || UserDefaults.standard.bool(forKey: Self.skippedKey)
        aalapName = UserDefaults.standard.string(forKey: "aalap.name") ?? ""
        aalapEmail = UserDefaults.standard.string(forKey: "aalap.email") ?? ""
        YouTubeStream.shared.cookie = Keychain.read("yt_cookie") ?? ""
        youTubeSignedIn = YouTubeStream.shared.signedIn
    }

    /// The name Home greets you with: Spotify's, else the one you typed on the Welcome page.
    var displayName: String? { userName ?? (aalapName.isEmpty ? nil : aalapName) }

    func setAccount(name: String, email: String) {
        aalapName = name.trimmingCharacters(in: .whitespaces)
        aalapEmail = email.trimmingCharacters(in: .whitespaces)
        UserDefaults.standard.set(aalapName, forKey: "aalap.name")
        UserDefaults.standard.set(aalapEmail, forKey: "aalap.email")
    }

    /// Spotify connected. During the first-run pages it stays there (Spotify shows a tick), as on
    /// Android; from Settings it simply takes effect.
    func logIn(cookie: String) {
        Keychain.write("sp_dc", cookie)
        AalapCore.shared.setSpotifyCookie(cookie: cookie)
        loggedIn = true
        Task { userName = try? await AalapCore.shared.userName() }
    }

    func youTubeLogIn(cookie: String) {
        Keychain.write("yt_cookie", cookie)
        YouTubeStream.shared.cookie = cookie
        youTubeSignedIn = YouTubeStream.shared.signedIn
    }

    func youTubeLogOut() {
        Keychain.delete("yt_cookie")
        YouTubeStream.shared.cookie = ""
        youTubeSignedIn = false
    }

    /// "Start listening" on the Connect page: into the app.
    func finishOnboarding() {
        UserDefaults.standard.set(true, forKey: Self.skippedKey)
        ready = true
    }

    func continueWithoutAccount() { finishOnboarding() }

    /// Logging out of Spotify keeps you in the app (songs play without it), as on Android.
    func logOut() {
        Keychain.delete("sp_dc")
        AalapCore.shared.setSpotifyCookie(cookie: "")
        loggedIn = false
        userName = nil
    }
}

/// Minimal Keychain wrapper for the login cookie (a password-equivalent, so not UserDefaults).
enum Keychain {
    private static func query(_ key: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "com.music.aalap",
         kSecAttrAccount as String: key]
    }

    static func read(_ key: String) -> String? {
        var q = query(key)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: AnyObject?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    static func write(_ key: String, _ value: String) {
        delete(key)
        var q = query(key)
        q[kSecValueData as String] = Data(value.utf8)
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
        SecItemAdd(q as CFDictionary, nil)
    }

    static func delete(_ key: String) {
        SecItemDelete(query(key) as CFDictionary)
    }
}
