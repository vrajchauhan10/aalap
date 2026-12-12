import Foundation

/// What the home-screen widget shows, handed from the app through an App Group (the one thing both
/// can read). Compiled into the app and the widget. The group id comes from `ALTAppGroups` in
/// Info.plist: SideStore rewrites it to the id it registers for your Apple ID.
struct SharedNowPlaying: Codable, Equatable {
    var title: String
    var artist: String
    var imageUrl: String
    var isPlaying: Bool
    var recent: [String]   // cover urls of the last songs, newest first

    static let groupFallback = "group.com.music.aalap.ios"
    static var groupId: String {
        (Bundle.main.infoDictionary?["ALTAppGroups"] as? [String])?.first ?? groupFallback
    }
    private static var defaults: UserDefaults? { UserDefaults(suiteName: groupId) }
    private static let key = "nowPlaying"

    static func read() -> SharedNowPlaying? {
        guard let d = defaults?.data(forKey: key) else { return nil }
        return try? JSONDecoder().decode(SharedNowPlaying.self, from: d)
    }

    @discardableResult
    static func write(_ v: SharedNowPlaying) -> Bool {
        guard let d = defaults, let data = try? JSONEncoder().encode(v) else { return false }
        d.set(data, forKey: key)
        return true
    }
}
