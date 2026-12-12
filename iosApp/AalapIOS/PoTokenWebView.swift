import WebKit
import AalapShared

/// Runs YouTube's BotGuard script in a hidden web page (the iPhone twin of Android's
/// `PoTokenWebView`). The shared Kotlin `PoTokenMinter` does the network and parsing and sends
/// small scripts here. The page is built on first use (not at launch) and reused.
@MainActor
final class PoTokenWebView: NSObject, PoTokenJs {
    private var web: WKWebView?

    private func page() async throws -> WKWebView {
        if let web { return web }
        let w = WKWebView(frame: .zero, configuration: WKWebViewConfiguration())
        w.customUserAgent = PoTokenMinter.companion.USER_AGENT
        guard let url = Bundle.main.url(forResource: "po_token", withExtension: "html"),
              let html = try? String(contentsOf: url, encoding: .utf8) else {
            throw NSError(domain: "PoToken", code: 1, userInfo: [NSLocalizedDescriptionKey: "po_token.html missing"])
        }
        // The script's origin has to look like YouTube's (BotGuard checks it).
        w.loadHTMLString(html, baseURL: URL(string: "https://www.youtube.com"))
        var ready = false
        for _ in 0..<100 where !ready {
            ready = ((try? await w.callAsyncJavaScript("return typeof runBotGuard === 'function'", contentWorld: .page)) as? Bool) ?? false
            if !ready { try await Task.sleep(nanoseconds: 100_000_000) }
        }
        guard ready else { throw NSError(domain: "PoToken", code: 2, userInfo: [NSLocalizedDescriptionKey: "page did not load"]) }
        web = w
        return w
    }

    func run(body: String) async throws -> String {
        let w = try await page()
        let r = try await w.callAsyncJavaScript(body, arguments: [:], in: nil, contentWorld: .page)
        return (r as? String) ?? String(describing: r ?? "")
    }
}
