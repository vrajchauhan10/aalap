import AppIntents

/// Siri and Shortcuts: "Hey Siri, pause in Aalap". iOS doesn't let an app listen for its own wake
/// word, so these App Intents are the iPhone's answer to Android's "Hey Aalap" (they also show in
/// the Shortcuts app and on the Action button). They act on the app's one player.
@MainActor
enum PlayerHandle {
    /// Set by `Player.init`; nil until the app has created its player.
    static weak var player: Player?
}

struct PlayPauseIntent: AppIntent {
    static let title: LocalizedStringResource = "Play or pause"
    static let description = IntentDescription("Plays or pauses what Aalap is playing.")
    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let p = PlayerHandle.player, p.current != nil else { return .result(dialog: "Nothing is queued in Aalap.") }
        p.toggle()
        return .result(dialog: p.isPlaying ? "Playing." : "Paused.")
    }
}

struct NextSongIntent: AppIntent {
    static let title: LocalizedStringResource = "Next song"
    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let p = PlayerHandle.player, p.current != nil else { return .result(dialog: "Nothing is playing in Aalap.") }
        p.next()
        return .result(dialog: "Next song.")
    }
}

struct PreviousSongIntent: AppIntent {
    static let title: LocalizedStringResource = "Previous song"
    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let p = PlayerHandle.player, p.current != nil else { return .result(dialog: "Nothing is playing in Aalap.") }
        p.previous()
        return .result(dialog: "Back.")
    }
}

struct PlayRecentIntent: AppIntent {
    static let title: LocalizedStringResource = "Play what I was listening to"
    static let description = IntentDescription("Starts your recently played songs.")
    static let openAppWhenRun = true
    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let p = PlayerHandle.player else { return .result(dialog: "Open Aalap once first.") }
        let recent = Array(History.shared.tracks.prefix(30))
        guard !recent.isEmpty else { return .result(dialog: "You haven't played anything yet.") }
        p.play(recent)
        return .result(dialog: "Playing your recent songs.")
    }
}

struct AalapShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: PlayPauseIntent(), phrases: ["Play or pause \(.applicationName)", "Pause \(.applicationName)", "Resume \(.applicationName)"],
                    shortTitle: "Play / pause", systemImageName: "playpause.fill")
        AppShortcut(intent: NextSongIntent(), phrases: ["Next song in \(.applicationName)", "Skip in \(.applicationName)"],
                    shortTitle: "Next song", systemImageName: "forward.fill")
        AppShortcut(intent: PreviousSongIntent(), phrases: ["Previous song in \(.applicationName)"],
                    shortTitle: "Previous song", systemImageName: "backward.fill")
        AppShortcut(intent: PlayRecentIntent(), phrases: ["Play my music in \(.applicationName)", "Play recent songs in \(.applicationName)"],
                    shortTitle: "Play recent", systemImageName: "music.note")
    }
}
