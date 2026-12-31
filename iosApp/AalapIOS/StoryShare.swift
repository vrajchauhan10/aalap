import AVFoundation
import AalapShared
import CoreImage
import Photos
import SwiftUI
import UIKit

/// Sharing a song to a story, as Spotify does and as on Android: only a picture of the song, or a
/// short video of its moving cover (Spotify Canvas) when it has one. No link or text is sent.
/// Snapchat gets it as a real snap (its editor opens with the picture or video, ready to send to a
/// friend), through Snap's Creative Kit; other apps get it through the iPhone's share sheet.
/// Everything here runs only when you share.
enum StoryShare {
    static let folder: URL = {
        let d = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("share", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }()

    /// The cover's average colour (Android uses its dark vibrant colour), as red, green, blue 0–1.
    static func accent(_ img: UIImage?) -> (Double, Double, Double) {
        let fallback = (0x3A / 255.0, 0x1A / 255.0, 0x08 / 255.0)
        guard let cg = img?.cgImage else { return fallback }
        let ci = CIImage(cgImage: cg)
        guard let avg = CIFilter(name: "CIAreaAverage", parameters: [kCIInputImageKey: ci, kCIInputExtentKey: CIVector(cgRect: ci.extent)])?.outputImage
        else { return fallback }
        var px = [UInt8](repeating: 0, count: 4)
        CIContext(options: [.workingColorSpace: NSNull()]).render(avg, toBitmap: &px, rowBytes: 4, bounds: CGRect(x: 0, y: 0, width: 1, height: 1), format: .RGBA8, colorSpace: nil)
        return (Double(px[0]) / 255, Double(px[1]) / 255, Double(px[2]) / 255)
    }

    /// The poster's background, chosen in the share sheet as on Spotify (and Android).
    enum PosterStyle: CaseIterable { case cover, blur, night }

    /// The story-sized picture card (1080 × 1920), drawn like Android's.
    @MainActor static func photo(cover: UIImage?, title: String, artist: String, style: PosterStyle = .cover) -> (UIImage, URL)? {
        let r = ImageRenderer(content: PhotoCard(cover: cover, accent: accent(cover), title: title, artist: artist, style: style))
        r.scale = 1
        guard let img = r.uiImage, let data = img.pngData() else { return nil }
        let url = folder.appendingPathComponent("aalap-story-\(style).png")
        guard (try? data.write(to: url)) != nil else { return nil }
        return (img, url)
    }

    /// What's drawn over the moving cover in the video (720 × 1280, see-through in the middle).
    @MainActor static func overlay(cover: UIImage?, title: String, artist: String) -> UIImage? {
        let r = ImageRenderer(content: VideoOverlay(cover: cover, title: title, artist: artist))
        r.scale = 1
        r.isOpaque = false
        return r.uiImage
    }

    /// The song's moving cover, downloaded (1–3 MB), or nil when it has none.
    static func canvas(_ t: AalapTrack) async -> URL? {
        guard let s = try? await AalapCore.shared.songVideo(track: t), let u = URL(string: s),
              let (tmp, resp) = try? await URLSession.shared.download(from: u),
              (resp as? HTTPURLResponse)?.statusCode ?? 200 < 400 else { return nil }
        let out = folder.appendingPathComponent("aalap-canvas.mp4")
        try? FileManager.default.removeItem(at: out)
        guard (try? FileManager.default.moveItem(at: tmp, to: out)) != nil else { return nil }
        return out
    }

    enum Failure: Error { case noVideo, export }

    /// The story video: the moving cover filling a 9:16 frame with [overlay] on top, played round
    /// until it's at least 9 s (Canvas loops are 3–8 s), no sound. Made with the iPhone's own
    /// video hardware in a few seconds.
    static func video(canvas: URL, overlay: UIImage) async throws -> URL {
        let asset = AVURLAsset(url: canvas)
        guard let src = try await asset.loadTracks(withMediaType: .video).first else { throw Failure.noVideo }
        let length = try await asset.load(.duration)
        let (natural, turn) = try await src.load(.naturalSize, .preferredTransform)
        let comp = AVMutableComposition()
        guard let track = comp.addMutableTrack(withMediaType: .video, preferredTrackID: kCMPersistentTrackID_Invalid) else { throw Failure.export }
        let rounds = max(1, min(4, Int((9.0 / max(length.seconds, 0.5)).rounded(.up))))
        var at = CMTime.zero
        for _ in 0..<rounds {
            try track.insertTimeRange(CMTimeRange(start: .zero, duration: length), of: src, at: at)
            at = at + length
        }
        // Fill the 9:16 frame (cropping the edges), whatever shape and turn the clip has.
        let size = CGSize(width: 720, height: 1280)
        let box = CGRect(origin: .zero, size: natural).applying(turn)
        let scale = max(size.width / abs(box.width), size.height / abs(box.height))
        let place = turn
            .concatenating(CGAffineTransform(translationX: -box.minX, y: -box.minY))
            .concatenating(CGAffineTransform(scaleX: scale, y: scale))
            .concatenating(CGAffineTransform(translationX: (size.width - abs(box.width) * scale) / 2, y: (size.height - abs(box.height) * scale) / 2))
        let layer = AVMutableVideoCompositionLayerInstruction(assetTrack: track)
        layer.setTransform(place, at: .zero)
        let step = AVMutableVideoCompositionInstruction()
        step.timeRange = CMTimeRange(start: .zero, duration: at)
        step.layerInstructions = [layer]
        let video = AVMutableVideoComposition()
        video.renderSize = size
        video.frameDuration = CMTime(value: 1, timescale: 30)
        video.instructions = [step]
        let frame = CGRect(origin: .zero, size: size)
        let parent = CALayer(); parent.frame = frame
        let picture = CALayer(); picture.frame = frame
        let words = CALayer(); words.frame = frame
        words.contents = overlay.cgImage
        words.contentsGravity = .resize
        parent.addSublayer(picture)
        parent.addSublayer(words)
        video.animationTool = AVVideoCompositionCoreAnimationTool(postProcessingAsVideoLayer: picture, in: parent)

        let out = folder.appendingPathComponent("aalap-story.mp4")
        try? FileManager.default.removeItem(at: out)
        guard let export = AVAssetExportSession(asset: comp, presetName: AVAssetExportPresetHighestQuality) else { throw Failure.export }
        export.outputURL = out
        export.outputFileType = .mp4
        export.videoComposition = video
        export.shouldOptimizeForNetworkUse = true
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            export.exportAsynchronously { done.resume() }
        }
        guard export.status == .completed else { throw export.error ?? Failure.export }
        return out
    }

    /// Aalap's Snap Kit app ("Aalap" in Snap's developer portal). Staging works for the Snapchat
    /// accounts listed there as testers; once Snap approves the app, switch to the Production id
    /// (e21b490b-68f6-492d-88cd-c7bc49f02eec) and it works for everyone. Both are public ids.
    static let snapClientID = "aec57c73-d4ba-4d6e-88cf-ebb3b429f4c2"
    /// Off until Snap approves Aalap's Snap Kit app: before that Snapchat refuses these shares
    /// ("Something went wrong") for everyone but the listed testers, so the Snapchat button stays
    /// hidden and Snapchat is reached through Share, which works for everyone. After approval: the
    /// Production id above, true.
    static let snapKitLive = false
    private static let snapPreview = "snapchat://creativekit/preview/1"

    @MainActor static var snapchatInstalled: Bool {
        snapKitLive && (URL(string: snapPreview).map { UIApplication.shared.canOpenURL($0) } ?? false)
    }
    /// Snapchat is on the phone at all (its plain link opens its camera).
    @MainActor static var snapchatApp: Bool {
        URL(string: "snapchat://").map { UIApplication.shared.canOpenURL($0) } ?? false
    }
    /// Until Snap approves Aalap, the iPhone's share sheet only hands Snapchat a picture to send in
    /// a chat (Android's Snapchat opens it as a snap). The closest to a snap for everyone: save the
    /// picture or video to Photos, then open Snapchat's camera, where it's one tap away in the
    /// photos strip and opens in the snap editor, ready for My Story.
    @MainActor static func openSnapchatCamera() {
        if let u = URL(string: "snapchat://") { UIApplication.shared.open(u) }
    }

    /// Opens Snapchat's snap editor with the picture or video filling the snap, ready to send to a
    /// friend or a story (Snap's Creative Kit "share to preview", done as Snap's own sample does,
    /// with no Snap library): the file goes on the pasteboard for five minutes and Snapchat takes it.
    @MainActor static func toSnapchat(_ file: URL, video: Bool) -> Bool {
        guard var link = URLComponents(string: snapPreview), let base = link.url, UIApplication.shared.canOpenURL(base),
              let data = try? Data(contentsOf: file) else { return false }
        let item: [String: Any] = [
            "com.snapchat.creativekit.clientID": snapClientID,
            video ? "com.snapchat.creativekit.backgroundVideo" : "com.snapchat.creativekit.backgroundImage": data,
        ]
        UIPasteboard.general.setItems([item], options: [.expirationDate: Date().addingTimeInterval(5 * 60)])
        link.queryItems = [
            URLQueryItem(name: "checkcount", value: String(UIPasteboard.general.changeCount)),
            URLQueryItem(name: "clientId", value: snapClientID),
            URLQueryItem(name: "appDisplayName", value: "Aalap"),
        ]
        guard let url = link.url else { return false }
        UIApplication.shared.open(url)
        return true
    }

    /// The iPhone's share sheet with just the file (Instagram, WhatsApp, Messages…).
    @MainActor static func present(_ file: URL) {
        guard let root = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first?.rootViewController
        else { return }
        var top = root
        while let p = top.presentedViewController { top = p }
        // The poster goes as a picture (Snapchat, Instagram and "Save Image" all take it); a video as its file.
        let item: Any = file.pathExtension == "png" ? (UIImage(contentsOfFile: file.path) ?? file) : file
        let sheet = UIActivityViewController(activityItems: [item], applicationActivities: nil)
        sheet.popoverPresentationController?.sourceView = top.view
        top.present(sheet, animated: true)
    }

    /// Keeps a copy in Photos (asks once, for adding only).
    static func save(_ file: URL, video: Bool) async -> Bool {
        let ok = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard ok == .authorized || ok == .limited else { return false }
        return (try? await PHPhotoLibrary.shared().performChanges {
            if video { PHAssetCreationRequest.creationRequestForAssetFromVideo(atFileURL: file) }
            else { PHAssetCreationRequest.creationRequestForAssetFromImage(atFileURL: file) }
        }) != nil
    }
}

private let gold = Color(red: 1, green: 0xC5 / 255, blue: 0x6B / 255)
private let mutedText = Color(red: 0xB8 / 255, green: 0xAF / 255, blue: 0xC9 / 255)
private let indigo = Color(red: 0x10 / 255, green: 0x0B / 255, blue: 0x1C / 255)

/// The song poster, laid out as Android's and Spotify's (pixels of a 1080 × 1920 story): one card
/// in the middle, the cover on top and the song and artist on a panel in the cover's colour, Aalap's
/// mark on the card, and "crafted by V" at the foot.
private struct PhotoCard: View {
    let cover: UIImage?
    let accent: (Double, Double, Double)
    let title: String
    let artist: String
    let style: StoryShare.PosterStyle

    private func tone(_ f: Double, lift: Bool = false) -> Color {
        var (r, g, b) = (accent.0 * f, accent.1 * f, accent.2 * f)
        if lift, max(r, g, b) < 0.32, max(r, g, b) > 0 { let k = 0.32 / max(r, g, b); r *= k; g *= k; b *= k }
        return Color(red: min(r, 1), green: min(g, 1), blue: min(b, 1))
    }

    var body: some View {
        ZStack(alignment: .topLeading) {
            background
            card.offset(x: 130, y: 360)
            Image("SplashSignature").resizable().scaledToFit().frame(width: 560)
                .frame(width: 1080).offset(y: 1830 - 224)
        }
        .frame(width: 1080, height: 1920, alignment: .topLeading)
        .clipped()
    }

    @ViewBuilder private var background: some View {
        switch style {
        case .cover:
            LinearGradient(colors: [tone(0.95, lift: true), tone(0.45)], startPoint: .top, endPoint: .bottom)
        case .blur:
            ZStack {
                // Drawn larger than the poster so the blur's soft edge falls outside it.
                if let cover { Image(uiImage: cover).resizable().scaledToFill().frame(width: 1500, height: 2400).blur(radius: 70).frame(width: 1080, height: 1920).clipped() } else { tone(0.6) }
                Color.black.opacity(0.35)
            }
        case .night:
            LinearGradient(colors: [Color(red: 0x24 / 255, green: 0x1A / 255, blue: 0x35 / 255), indigo], startPoint: .top, endPoint: .bottom)
        }
    }

    private var card: some View {
        VStack(alignment: .leading, spacing: 0) {
            Group {
                if let cover { Image(uiImage: cover).resizable().scaledToFill() } else { Color(red: 0x2A / 255, green: 0x21 / 255, blue: 0x40 / 255) }
            }
            .frame(width: 820, height: 820).clipped()
            ZStack(alignment: .bottomTrailing) {
                VStack(alignment: .leading, spacing: 6) {
                    Text(title).font(.system(size: 62, weight: .bold)).foregroundStyle(.white).lineLimit(2)
                    Text(artist).font(.system(size: 40)).foregroundStyle(Color(red: 0xE6 / 255, green: 0xDD / 255, blue: 0xF2 / 255)).lineLimit(1)
                        .padding(.trailing, 150)
                }
                .padding(.horizontal, 56).padding(.top, 36)
                .frame(width: 820, height: 300, alignment: .topLeading)
                Image("ShareIcon").resizable().frame(width: 80, height: 80)
                    .clipShape(RoundedRectangle(cornerRadius: 19, style: .continuous))
                    .padding(.trailing, 56).padding(.bottom, 46)
            }
            .frame(width: 820, height: 300)
            .background(style == .night ? Color(red: 0x16 / 255, green: 0x10 / 255, blue: 0x1F / 255) : tone(0.62))
        }
        .clipShape(RoundedRectangle(cornerRadius: 48, style: .continuous))
        .shadow(color: .black.opacity(0.28), radius: 30, y: 18)
    }
}

/// The words over the moving cover, as on Android's story video.
private struct VideoOverlay: View {
    let cover: UIImage?
    let title: String
    let artist: String

    var body: some View {
        ZStack(alignment: .topLeading) {
            VStack(spacing: 0) {
                LinearGradient(colors: [.black.opacity(0.6), .clear], startPoint: .top, endPoint: .bottom).frame(height: 260)
                Spacer(minLength: 0)
                LinearGradient(colors: [.clear, .black.opacity(0.9)], startPoint: .top, endPoint: .bottom).frame(height: 660)
            }
            Text("NOW LISTENING").font(.system(size: 26, weight: .bold)).foregroundStyle(gold)
                .padding(.leading, 56).padding(.top, 96)
            HStack(alignment: .top, spacing: 28) {
                Group {
                    if let cover { Image(uiImage: cover).resizable().scaledToFill() } else { Color(red: 0x2A / 255, green: 0x21 / 255, blue: 0x40 / 255) }
                }
                .frame(width: 176, height: 176).clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                VStack(alignment: .leading, spacing: 8) {
                    Text(title).font(.system(size: 40, weight: .bold)).foregroundStyle(.white).lineLimit(2)
                    Text(artist).font(.system(size: 28)).foregroundStyle(mutedText).lineLimit(2)
                }
                .padding(.top, 8)
            }
            .frame(width: 720 - 56 - 48, alignment: .leading)
            .padding(.leading, 56).padding(.top, 900)
            HStack(spacing: 18) {
                Image("ShareIcon").resizable().frame(width: 68, height: 68).clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                Text("Aalap").font(.system(size: 34, weight: .bold)).foregroundStyle(.white)
            }
            .padding(.leading, 56).padding(.top, 1280 - 92 - 34)
            Image("SplashSignature").resizable().scaledToFit().frame(width: 240)
                .padding(.leading, 720 - 56 - 240).padding(.top, 1280 - 64 - 96)
        }
        .frame(width: 720, height: 1280, alignment: .topLeading)
    }
}

/// "Share to your story": a preview of exactly what's sent, Video / Photo when the song has a
/// moving cover, then Share (the iPhone's sheet: Snapchat, Instagram, WhatsApp…) or Save to Photos.
struct StoryShareSheet: View {
    let track: AalapTrack
    @State private var photo: UIImage?
    @State private var photoFile: URL?
    @State private var overlay: UIImage?
    @State private var canvas: URL?
    @State private var looking = true
    // The poster first, as Spotify does; Video is one tap away when the song has a moving cover.
    @State private var useVideo = false
    @State private var videoFile: URL?
    @State private var busy = false
    @State private var note: String?
    @State private var cover: UIImage?
    @State private var style: StoryShare.PosterStyle = .cover

    private var showVideo: Bool { useVideo && canvas != nil && overlay != nil }

    var body: some View {
        VStack(spacing: 0) {
            Capsule().fill(Theme.hairline).frame(width: 36, height: 5).padding(.top, 8)
            Text("Share to your story").font(.headline).foregroundStyle(Theme.text).padding(.top, 14)
            Text("\(track.title) · \(track.artists)").font(.footnote).foregroundStyle(Theme.muted).lineLimit(1)
                .padding(.top, 2).padding(.horizontal, 24)
            preview.padding(.top, 14)
            // The poster's background, as Spotify lets you pick: the cover's colour, the cover
            // blurred, or night.
            Group {
                if !showVideo {
                    HStack(spacing: 14) {
                        ForEach(StoryShare.PosterStyle.allCases, id: \.self) { st in
                            swatch(st).frame(width: 28, height: 28).clipShape(Circle())
                                .overlay(Circle().stroke(style == st ? Color.white : Color.white.opacity(0.2), lineWidth: style == st ? 2 : 1))
                                .onTapGesture { if !busy { pick(st) } }
                                .accessibilityLabel(st == .cover ? "Cover colour" : st == .blur ? "Blurred cover" : "Night")
                        }
                    }
                }
            }
            .frame(height: 28).padding(.top, 10)
            Group {
                if looking {
                    Text("Looking for the song's moving cover…").font(.caption).foregroundStyle(Theme.muted)
                } else if canvas != nil {
                    Picker("Share as", selection: $useVideo) {
                        Text("Photo").tag(false)
                        Text("Video").tag(true)
                    }
                    .pickerStyle(.segmented).frame(width: 200).disabled(busy)
                }
            }
            .frame(height: 34).padding(.top, 8)
            HStack(spacing: 10) {
                if StoryShare.snapchatInstalled || StoryShare.snapchatApp {
                    Button { go(.snapchat) } label: {
                        Text("Snapchat").font(.headline).foregroundStyle(.black)
                            .frame(maxWidth: .infinity).padding(.vertical, 14)
                            .background(Color(red: 1, green: 0.988, blue: 0), in: Capsule())
                    }
                }
                Button { go(.share) } label: {
                    Label("Share", systemImage: "square.and.arrow.up").font(.headline).foregroundStyle(.black)
                        .frame(maxWidth: .infinity).padding(.vertical, 14).glassAccent(Capsule())
                }
                Button { go(.save) } label: {
                    Label("Save", systemImage: "arrow.down.to.line").font(.headline).foregroundStyle(Theme.text)
                        .frame(maxWidth: .infinity).padding(.vertical, 14).glass(Capsule(), interactive: true)
                }
            }
            .buttonStyle(.plain).disabled(photoFile == nil || busy)
            .padding(.horizontal, 24).padding(.top, 12)
            Text(note ?? (StoryShare.snapchatInstalled
                ? "Snapchat opens it as a snap to send to a friend. Instagram and WhatsApp are in Share. Only the \(showVideo ? "video" : "picture") is sent, no link."
                : StoryShare.snapchatApp
                ? "Snapchat saves it to Photos and opens the camera: pick it from your photos, then send it to your Story. Instagram and WhatsApp are in Share."
                : "Tap Share, then Snapchat, Instagram or WhatsApp. Only the \(showVideo ? "video" : "picture") is sent, no link."))
                .font(.caption).foregroundStyle(Theme.muted).multilineTextAlignment(.center)
                .padding(.horizontal, 28).padding(.top, 10).padding(.bottom, 16)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(Backdrop().ignoresSafeArea())
        .presentationDetents([.large])
        .task(id: track.id) { await prepare() }
    }

    private var preview: some View {
        ZStack {
            Color(red: 0x24 / 255, green: 0x1A / 255, blue: 0x35 / 255)
            if showVideo, let canvas, let overlay {
                LoopingVideo(url: canvas)
                Image(uiImage: overlay).resizable()
            } else if let photo {
                Image(uiImage: photo).resizable()
            } else {
                ProgressView().tint(Theme.accent)
            }
            if busy {
                Color.black.opacity(0.55)
                VStack(spacing: 8) {
                    ProgressView().tint(Theme.accent)
                    Text(showVideo ? "Making your video…" : "Getting it ready…").font(.caption).foregroundStyle(.white)
                }
            }
        }
        .frame(width: 440 * 9 / 16, height: 440)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(Theme.hairline, lineWidth: 1))
    }

    @ViewBuilder private func swatch(_ st: StoryShare.PosterStyle) -> some View {
        let a = StoryShare.accent(cover)
        let tint = Color(red: a.0, green: a.1, blue: a.2)
        switch st {
        case .cover: tint
        case .blur: LinearGradient(colors: [tint, Color(red: 0.55, green: 0.42, blue: 0.62), tint], startPoint: .topLeading, endPoint: .bottomTrailing)
        case .night: Color(red: 0x24 / 255, green: 0x1A / 255, blue: 0x35 / 255)
        }
    }

    private func pick(_ st: StoryShare.PosterStyle) {
        style = st
        if let (img, file) = StoryShare.photo(cover: cover, title: track.title, artist: track.artists, style: st) {
            photo = img; photoFile = file
        }
    }

    private func prepare() async {
        let cover = await CoverCache.shared.image(AalapCore.shared.coverHd(url: track.imageUrl), px: 1000)
        self.cover = cover
        if let (img, file) = StoryShare.photo(cover: cover, title: track.title, artist: track.artists, style: style) {
            photo = img; photoFile = file
        }
        overlay = StoryShare.overlay(cover: cover, title: track.title, artist: track.artists)
        #if DEBUG
        // Checks on the simulator, which has no Spotify login: a local clip stands in for the cover's video.
        if let i = CommandLine.arguments.firstIndex(of: "-storyCanvas"), i + 1 < CommandLine.arguments.count {
            canvas = URL(fileURLWithPath: CommandLine.arguments[i + 1]); looking = false; autoShare(); return
        }
        #endif
        canvas = await StoryShare.canvas(track)
        looking = false
    }

    #if DEBUG
    /// Screen checks: "-storyAutoShare 1" makes the file and opens the share sheet without a tap.
    private func autoShare() { if UserDefaults.standard.bool(forKey: "storyAutoShare") { go(.share) } }
    #endif

    private enum Target { case snapchat, share, save }

    private func go(_ target: Target) {
        guard !busy, let photoFile else { return }
        busy = true
        note = nil
        let wantVideo = showVideo
        Task {
            var file = photoFile
            if wantVideo, let canvas, let overlay {
                if let v = videoFile {
                    file = v
                } else if let v = try? await StoryShare.video(canvas: canvas, overlay: overlay) {
                    videoFile = v; file = v
                } else {
                    // The video couldn't be made: the picture still works.
                    busy = false
                    note = "Couldn't make the video. Try Photo."
                    return
                }
            }
            busy = false
            switch target {
            case .snapchat:
                if StoryShare.snapchatInstalled {
                    if !StoryShare.toSnapchat(file, video: file.pathExtension == "mp4") { StoryShare.present(file) }
                } else if await StoryShare.save(file, video: file.pathExtension == "mp4") {
                    note = "Saved. In Snapchat, tap the photos button by the shutter, pick it, then Send To → My Story."
                    // A moment to read where to find it before Snapchat takes over the screen.
                    try? await Task.sleep(nanoseconds: 1_500_000_000)
                    StoryShare.openSnapchatCamera()
                } else {
                    note = "Couldn't save it. Allow Aalap to add to Photos in Settings, or use Share."
                }
            case .share:
                StoryShare.present(file)
            case .save:
                let ok = await StoryShare.save(file, video: file.pathExtension == "mp4")
                note = ok ? "Saved to Photos." : "Couldn't save it. Allow Aalap to add to Photos in Settings."
            }
        }
    }
}
