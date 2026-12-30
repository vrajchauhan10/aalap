import SwiftUI
import WebKit
import AalapShared

/// First run, as on Android: the Welcome page (your Aalap name and email, kept on this phone),
/// then "Connect your music" (Spotify, YouTube Music, the backup sources). Songs play either way.
struct WelcomeView: View {
    /// Straight to "Connect your music" when the Welcome page was already filled in (as Android).
    @State private var connecting = !(UserDefaults.standard.string(forKey: "aalap.name") ?? "").isEmpty

    // A plain switch between the two pages, not a navigation push: on iOS 26.2 (iPhone 11) the
    // push after Continue never happened, though the details were saved.
    var body: some View {
        ZStack {
            if connecting {
                ConnectServicesView(firstRun: true, onBack: { withAnimation(.easeInOut(duration: 0.3)) { connecting = false } })
                    .transition(.move(edge: .trailing))
            } else {
                WelcomeAccountPage { withAnimation(.easeInOut(duration: 0.3)) { connecting = true } }
                    .transition(.move(edge: .leading))
            }
        }
    }
}

private struct WelcomeAccountPage: View {
    @EnvironmentObject private var session: Session
    let onNext: () -> Void
    @State private var name = ""
    @State private var email = ""
    @State private var error = ""
    @State private var shown = false
    @FocusState private var field: Int?

    private var emailOK: Bool {
        email.trimmingCharacters(in: .whitespaces).range(of: #"^[^@\s]+@[^@\s]+\.[^@\s]+$"#, options: .regularExpression) != nil
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                Spacer().frame(height: field == nil ? 56 : 12)
                Image("Logo").resizable().frame(width: field == nil ? 96 : 52, height: field == nil ? 96 : 52)
                    .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                    .arrive(shown, 0)
                VStack(spacing: 4) {
                    Text("Aalap").font(.system(size: 40, weight: .bold)).foregroundStyle(Theme.text)
                    Text("All your music. One app.").font(.callout).foregroundStyle(Theme.muted)
                    if field == nil {
                        HStack(spacing: 8) {
                            ForEach(["Smart radio", "Blend with friends", "Ask Aalap"], id: \.self) { f in
                                Text(f).font(.caption).foregroundStyle(Theme.text).lineLimit(1).fixedSize()
                                    .padding(.horizontal, 12).padding(.vertical, 6).glass(Capsule())
                            }
                        }
                        .padding(.top, 14)
                    }
                }
                .padding(.top, 18).arrive(shown, 1)
                Spacer().frame(height: field == nil ? 34 : 16)

                VStack(spacing: 12) {
                    WelcomeField(title: "Your name", text: $name, focused: field == 0)
                        .focused($field, equals: 0).textContentType(.name).submitLabel(.next)
                        .onSubmit { field = 1 }
                    WelcomeField(title: "Email", text: $email, focused: field == 1)
                        .focused($field, equals: 1).textContentType(.emailAddress).keyboardType(.emailAddress)
                        .textInputAutocapitalization(.never).autocorrectionDisabled().submitLabel(.done)
                        .onSubmit(submit)
                    if !error.isEmpty {
                        Text(error).font(.footnote).foregroundStyle(Color(red: 0.9, green: 0.45, blue: 0.45))
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                .arrive(shown, 2)
                .onChange(of: name) { _ in error = "" }
                .onChange(of: email) { _ in error = "" }

                Button(action: submit) {
                    Text("Continue").font(.headline).foregroundStyle(.black)
                        .frame(maxWidth: .infinity).padding(.vertical, 16)
                        .glassAccent(Capsule())
                        .opacity(!name.trimmingCharacters(in: .whitespaces).isEmpty && emailOK ? 1 : 0.6)
                }
                .buttonStyle(.plain)
                .padding(.top, 22).arrive(shown, 3)

                VStack(spacing: 8) {
                    Text("Next you'll connect your music once. Use the same Google account everywhere and it's a tap each.")
                        .font(.caption).foregroundStyle(Theme.muted)
                    Text("Your name and email stay on this phone.")
                        .font(.caption2).foregroundStyle(Theme.muted.opacity(0.8))
                }
                .multilineTextAlignment(.center)
                .padding(.top, 16).arrive(shown, 4)
                Signature().frame(maxWidth: .infinity, alignment: .trailing).padding(.top, 28).arrive(shown, 5)
            }
            .padding(.horizontal, 28)
            .animation(.easeOut(duration: 0.25), value: field)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(Backdrop())
        .onAppear {
            name = session.aalapName; email = session.aalapEmail
            withAnimation(.easeOut(duration: 0.5)) { shown = true }
        }
    }

    private func submit() {
        if name.trimmingCharacters(in: .whitespaces).isEmpty { error = "Enter your name"; return }
        if !emailOK { error = "Enter a valid email"; return }
        session.setAccount(name: name, email: email)
        field = nil
        onNext()
    }
}

private extension View {
    /// The parts come in one after another, as on Android's Welcome page.
    func arrive(_ shown: Bool, _ step: Int) -> some View {
        opacity(shown ? 1 : 0).offset(y: shown ? 0 : 24)
            .animation(.easeOut(duration: 0.52).delay(Double(step) * 0.11), value: shown)
    }
}

/// A rounded glass field with a saffron edge while you type.
private struct WelcomeField: View {
    let title: String
    @Binding var text: String
    let focused: Bool

    var body: some View {
        TextField("", text: $text, prompt: Text(title).foregroundColor(Theme.muted))
            .foregroundStyle(Theme.text)
            .padding(.horizontal, 18).frame(height: 54)
            .glass(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(Theme.accent, lineWidth: 1.5).opacity(focused ? 1 : 0))
            .accessibilityLabel(title)
    }
}

/// "Connect your music", as on Android: two sign-ins (Spotify optional, YouTube Music
/// recommended), then the backup sources that need no login. Also reachable from Settings.
struct ConnectServicesView: View {
    let firstRun: Bool
    /// First run only: back to the Welcome page to change your name or email.
    var onBack: (() -> Void)? = nil
    @EnvironmentObject private var session: Session
    @ObservedObject private var settings = Settings.shared
    @State private var spotifyLogin = false
    @State private var youTubeLogin = false

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    if let onBack {
                        Button(action: onBack) {
                            Image(systemName: "chevron.left").font(.body.weight(.semibold)).foregroundStyle(Theme.text)
                                .frame(width: 44, height: 44).glass(Circle(), interactive: true)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Back")
                        .padding(.top, 8)
                    }
                    Text("Connect your music").font(.system(size: 28, weight: .bold)).foregroundStyle(Theme.text)
                        .padding(.top, firstRun ? 16 : 8)
                    Text("Sign in to bring your library and likes, or start without an account: songs play either way.")
                        .font(.subheadline).foregroundStyle(Theme.muted).padding(.top, 4).padding(.bottom, 8)

                    StepLabel("Sign in")
                    SignInCard(logo: "BrandSpotify", name: "Spotify", tag: "Optional",
                               role: "Your library, playlists and likes", connected: session.loggedIn) { spotifyLogin = true }
                    SignInCard(logo: "BrandYouTubeMusic", name: "YouTube Music", tag: "Recommended",
                               role: "Your own YouTube Music radio for next songs", connected: session.youTubeSignedIn) { youTubeLogin = true }

                    StepLabel("Backup sources · no login")
                    VStack(spacing: 0) {
                        ServiceSwitch(logo: "BrandJioSaavn", name: "JioSaavn", status: "Plays in 320 kbps when it has the song", on: $settings.saavnOn)
                        Divider().overlay(Theme.hairline).padding(.leading, 66)
                        ServiceSwitch(logo: "BrandGaana", name: "Gaana", status: "Last backup, so a song always plays", on: $settings.gaanaOn)
                    }
                    .glass(RoundedRectangle(cornerRadius: 18, style: .continuous))
                }
                .padding(.horizontal, 22).padding(.bottom, 16)
            }
            if firstRun {
                VStack(spacing: 10) {
                    Button { session.finishOnboarding() } label: {
                        Text(session.loggedIn || session.youTubeSignedIn ? "Start listening" : "Start without signing in")
                            .font(.headline).foregroundStyle(.black)
                            .frame(maxWidth: .infinity).padding(.vertical, 16)
                            .glassAccent(Capsule())
                    }
                    .buttonStyle(.plain)
                    if !session.youTubeSignedIn {
                        Text(session.loggedIn ? "You can sign in to YouTube Music later from Settings."
                             : "You can sign in to YouTube Music or Spotify later from Settings.")
                            .font(.caption).foregroundStyle(Theme.muted).multilineTextAlignment(.center)
                    }
                    // The maker's mark, bottom-right, as on Android's connect page.
                    Signature().frame(maxWidth: .infinity, alignment: .trailing)
                }
                .padding(.horizontal, 22).padding(.vertical, 12)
            }
        }
        .background(Backdrop())
        .navigationTitle(firstRun ? "" : "Connect your music")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $spotifyLogin) {
            SpotifyLoginSheet { cookie in
                spotifyLogin = false
                session.logIn(cookie: cookie)
            }
        }
        .sheet(isPresented: $youTubeLogin) {
            YouTubeLoginSheet(signedIn: session.youTubeSignedIn, onSignOut: { session.youTubeLogOut(); youTubeLogin = false }) { cookie in
                youTubeLogin = false
                session.youTubeLogIn(cookie: cookie)
            }
        }
    }
}

private struct StepLabel: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View {
        Text(text.uppercased()).font(.caption2.weight(.bold)).tracking(1.2).foregroundStyle(Theme.accent)
            .padding(.top, 18).padding(.bottom, 8)
    }
}

/// A sign-in card: logo, what it brings, and a clear Sign in / Connected state.
private struct SignInCard: View {
    let logo: String, name: String, tag: String, role: String
    let connected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Image(logo).resizable().frame(width: 42, height: 42)
                VStack(alignment: .leading, spacing: 3) {
                    Text(name).font(.headline).foregroundStyle(Theme.text).lineLimit(1)
                    Text(tag).font(.caption2.weight(.semibold)).foregroundStyle(Theme.accent).lineLimit(1).fixedSize()
                        .padding(.horizontal, 8).padding(.vertical, 2).background(Capsule().fill(Theme.accent.opacity(0.14)))
                    Text(role).font(.caption).foregroundStyle(Theme.muted).multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                if connected {
                    VStack(spacing: 2) {
                        Image(systemName: "checkmark").font(.caption.bold()).foregroundStyle(.black)
                            .frame(width: 26, height: 26).background(Circle().fill(Theme.accent))
                        Text("Change").font(.caption2).foregroundStyle(Theme.muted)
                    }
                } else {
                    Text("Sign in").font(.subheadline.weight(.semibold)).foregroundStyle(.black).lineLimit(1).fixedSize()
                        .padding(.horizontal, 14).padding(.vertical, 8).background(Capsule().fill(Theme.accent))
                }
            }
            .padding(14)
            .glass(RoundedRectangle(cornerRadius: 18, style: .continuous), interactive: true)
            .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(Theme.accent.opacity(0.5)).opacity(connected ? 1 : 0))
        }
        .buttonStyle(.plain)
        .padding(.vertical, 5)
        .accessibilityLabel("\(name), \(connected ? "connected" : "sign in")")
    }
}

private struct ServiceSwitch: View {
    let logo: String, name: String, status: String
    @Binding var on: Bool

    var body: some View {
        Toggle(isOn: $on) {
            HStack(spacing: 14) {
                Image(logo).resizable().frame(width: 36, height: 36)
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).font(.headline).foregroundStyle(Theme.text)
                    Text(status).font(.caption).foregroundStyle(Theme.muted).fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .tint(Theme.accent)
        .padding(.horizontal, 14).padding(.vertical, 12)
    }
}

/// Google's sign-in page for YouTube Music. Once music.youtube.com has your SAPISID cookie the
/// sign-in is there (the same check Android makes). Shown with Safari's name: Google refuses
/// sign-in inside an app's built-in browser otherwise.
struct YouTubeLoginSheet: View {
    let signedIn: Bool
    let onSignOut: () -> Void
    let onCookie: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            YouTubeWebView(onCookie: onCookie)
                .ignoresSafeArea(edges: .bottom)
                .navigationTitle("YouTube Music")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                    if signedIn {
                        ToolbarItem(placement: .destructiveAction) { Button("Sign out", role: .destructive, action: onSignOut) }
                    }
                }
        }
    }
}

private struct YouTubeWebView: UIViewRepresentable {
    let onCookie: (String) -> Void
    static let loginUrl = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=https%3A%2F%2Fmusic.youtube.com%2F"

    func makeCoordinator() -> Coordinator { Coordinator(onCookie: onCookie) }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        let web = WKWebView(frame: .zero, configuration: config)
        web.customUserAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1"
        web.navigationDelegate = context.coordinator
        web.load(URLRequest(url: URL(string: Self.loginUrl)!))
        return web
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        let onCookie: (String) -> Void
        private var done = false
        init(onCookie: @escaping (String) -> Void) { self.onCookie = onCookie }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            guard webView.url?.host == "music.youtube.com" else { return }
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                let yt = cookies.filter { $0.domain.hasSuffix("youtube.com") }
                guard let self, !self.done, yt.contains(where: { $0.name == "SAPISID" && !$0.value.isEmpty }) else { return }
                self.done = true
                let header = yt.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
                DispatchQueue.main.async { self.onCookie(header) }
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
