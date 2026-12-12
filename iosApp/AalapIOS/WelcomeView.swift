import SwiftUI
import WebKit
import AalapShared

/// First screen: log in with Spotify (for your library, likes and Home) or continue without.
struct WelcomeView: View {
    @EnvironmentObject private var session: Session
    @State private var showLogin = false

    var body: some View {
        ZStack {
            Theme.background.ignoresSafeArea()
            VStack(spacing: 24) {
                Spacer()
                Image("Logo")
                    .resizable()
                    .frame(width: 120, height: 120)
                    .clipShape(RoundedRectangle(cornerRadius: 28, style: .continuous))
                Text("Aalap").font(.system(size: 40, weight: .bold))
                Text("Your music, your playlists, every song.")
                    .foregroundStyle(.secondary)
                Spacer()
                Button {
                    showLogin = true
                } label: {
                    Text("Log in with Spotify")
                        .font(.headline)
                        .frame(maxWidth: .infinity)
                        .padding()
                        .background(Theme.accent, in: Capsule())
                        .foregroundStyle(.black)
                }
                Button("Continue without an account") { session.continueWithoutAccount() }
                    .foregroundStyle(.secondary)
                Text("Logging in brings your Home, Liked Songs and playlists.\nUse email/username and password — Google sign-in doesn't work inside apps.")
                    .font(.footnote)
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
            }
            .padding(28)
        }
        .sheet(isPresented: $showLogin) {
            SpotifyLoginSheet { cookie in
                showLogin = false
                session.logIn(cookie: cookie)
            }
        }
    }
}

/// Spotify's own login page; once it sets the `sp_dc` cookie we have the login.
struct SpotifyLoginSheet: View {
    let onCookie: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            SpotifyWebView(onCookie: onCookie)
                .ignoresSafeArea(edges: .bottom)
                .navigationTitle("Log in")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                }
        }
    }
}

struct SpotifyWebView: UIViewRepresentable {
    let onCookie: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onCookie: onCookie) }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        let web = WKWebView(frame: .zero, configuration: config)
        web.navigationDelegate = context.coordinator
        context.coordinator.web = web
        // Start clean (like Android), so an old half-login can't get in the way.
        let store = config.websiteDataStore.httpCookieStore
        store.getAllCookies { cookies in
            let group = DispatchGroup()
            for c in cookies where c.domain.contains("spotify") {
                group.enter()
                store.delete(c) { group.leave() }
            }
            group.notify(queue: .main) {
                web.load(URLRequest(url: URL(string: AalapCore.shared.spotifyLoginUrl)!))
            }
        }
        return web
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        let onCookie: (String) -> Void
        weak var web: WKWebView?
        private var done = false

        init(onCookie: @escaping (String) -> Void) { self.onCookie = onCookie }

        // Checked after each page load: Spotify sets sp_dc on .spotify.com when you log in.
        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                guard let self, !self.done,
                      let c = cookies.first(where: { $0.name == "sp_dc" && $0.domain.contains("spotify.com") && !$0.value.isEmpty })
                else { return }
                self.done = true
                DispatchQueue.main.async { self.onCookie(c.value) }
            }
        }
    }
}
