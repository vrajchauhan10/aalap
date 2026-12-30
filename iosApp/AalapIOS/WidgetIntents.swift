import AppIntents

/// The home-screen widget's buttons (Previous, Play / pause, Next), as on Android's widget. They
/// are audio actions, so iOS runs them inside the app (starting it in the background if needed)
/// where the player lives; the widget only draws the buttons. Compiled into the app and the widget.
enum WidgetActions {
    /// Set by the app as it starts: "toggle", "next" or "previous".
    @MainActor static var handler: (@MainActor (String) -> Void)?
}

@available(iOS 17.0, *)
struct WidgetPlayPauseIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Play or pause"
    static var isDiscoverable: Bool { false }
    init() {}
    @MainActor func perform() async throws -> some IntentResult { WidgetActions.handler?("toggle"); return .result() }
}

@available(iOS 17.0, *)
struct WidgetNextIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Next song"
    static var isDiscoverable: Bool { false }
    init() {}
    @MainActor func perform() async throws -> some IntentResult { WidgetActions.handler?("next"); return .result() }
}

@available(iOS 17.0, *)
struct WidgetPreviousIntent: AudioPlaybackIntent {
    static let title: LocalizedStringResource = "Previous song"
    static var isDiscoverable: Bool { false }
    init() {}
    @MainActor func perform() async throws -> some IntentResult { WidgetActions.handler?("previous"); return .result() }
}
