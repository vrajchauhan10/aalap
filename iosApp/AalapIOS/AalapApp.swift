import SwiftUI
import AVFoundation
import AalapShared

@main
struct AalapApp: App {
    @StateObject private var session = Session()
    @StateObject private var player = Player()
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var settings = Settings.shared

    init() {
        // The shared engine's storage: settings in UserDefaults, learning data in an sqlite3 file.
        AppleSetupKt.installAppleDefaults(userId: "local")
        // Music: keeps playing when the phone is locked or the silent switch is on.
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default, policy: .longFormAudio)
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
            .environmentObject(session)
            .environmentObject(player)
            .onAppear { _ = Settings.shared }
            .preferredColorScheme(settings.colorScheme)
            .tint(Theme.accent)
        }
        .onChange(of: scenePhase) { phase in
            // The progress ticker only runs while the app is on screen (battery).
            player.setScreenVisible(phase == .active)
            if phase == .background { player.saveState() }
            if phase == .active { TrainerRunner.shared.maybeRun() }
        }
    }
}

/// The same palettes as Android: deep indigo (dark) and warm cream (light). Colors adapt to the
/// current appearance, which Settings → Theme forces or leaves to the phone.
enum Theme {
    private static func dynamic(dark: UInt32, light: UInt32) -> Color {
        func ui(_ v: UInt32) -> UIColor {
            UIColor(red: CGFloat((v >> 16) & 0xFF) / 255, green: CGFloat((v >> 8) & 0xFF) / 255, blue: CGFloat(v & 0xFF) / 255, alpha: 1)
        }
        return Color(UIColor { $0.userInterfaceStyle == .dark ? ui(dark) : ui(light) })
    }
    static let background = dynamic(dark: 0x120C22, light: 0xFFF8F1)
    static let accent = dynamic(dark: 0xFF8A3D, light: 0xD9600F)
    static let gold = dynamic(dark: 0xFFC56B, light: 0xB86E00)
}

/// Login state: the Spotify cookie lives in the Keychain and is handed to the shared core.
@MainActor
final class Session: ObservableObject {
    @Published private(set) var ready: Bool
    @Published private(set) var loggedIn: Bool
    @Published var userName: String?

    private static let skippedKey = "aalap.skippedLogin"

    init() {
        let cookie = Keychain.read("sp_dc") ?? ""
        AalapCore.shared.setSpotifyCookie(cookie: cookie)
        loggedIn = !cookie.isEmpty
        ready = !cookie.isEmpty || UserDefaults.standard.bool(forKey: Self.skippedKey)
    }

    func logIn(cookie: String) {
        Keychain.write("sp_dc", cookie)
        AalapCore.shared.setSpotifyCookie(cookie: cookie)
        loggedIn = true
        ready = true
        Task { userName = try? await AalapCore.shared.userName() }
    }

    func continueWithoutAccount() {
        UserDefaults.standard.set(true, forKey: Self.skippedKey)
        ready = true
    }

    func logOut() {
        Keychain.delete("sp_dc")
        AalapCore.shared.setSpotifyCookie(cookie: "")
        UserDefaults.standard.set(false, forKey: Self.skippedKey)
        loggedIn = false
        userName = nil
        ready = false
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
