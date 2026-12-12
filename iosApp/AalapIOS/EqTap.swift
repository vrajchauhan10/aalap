import AVFoundation
import MediaToolbox
import AalapShared

/// The equalizer and bass boost: an audio tap on the playing item that runs the shared filters
/// (`AalapEq` computes them, so the five bands and presets match Android). It is only attached when
/// Sound settings are on, so a flat setup costs nothing.
final class EqContext {
    var lock = os_unfair_lock_s()
    var filters: [[Double]] = []
    var channels = 2
    // Per filter, per channel: x1, x2, y1, y2.
    var state: [[[Double]]] = []
    var sampleRate = 44_100.0
    /// Measured level before / after the filters (for checking the tap really changes the sound).
    var sumIn = 0.0, sumOut = 0.0, count = 0.0

    func rebuild() {
        let s = Sound.shared
        let f = AalapSound.shared.filters(gains: s.gains.map { KotlinFloat(value: $0) }, bassStrength: Int32(s.bass), sampleRate: sampleRate)
            .map { $0.map { ($0 as NSNumber).doubleValue } }
        os_unfair_lock_lock(&lock)
        filters = f
        if state.count != f.count || state.first?.count != channels {
            state = Array(repeating: Array(repeating: [0, 0, 0, 0], count: channels), count: f.count)
        }
        os_unfair_lock_unlock(&lock)
    }

    func process(_ list: UnsafeMutablePointer<AudioBufferList>, frames: Int) {
        let buffers = UnsafeMutableAudioBufferListPointer(list)
        os_unfair_lock_lock(&lock)
        defer { os_unfair_lock_unlock(&lock) }
        let nonInterleaved = buffers.count > 1
        for (b, buf) in buffers.enumerated() {
            guard let data = buf.mData?.assumingMemoryBound(to: Float.self) else { continue }
            let ch = nonInterleaved ? 1 : Int(buf.mNumberChannels)
            for c in 0..<ch {
                let channel = nonInterleaved ? b : c
                for i in 0..<frames {
                    let idx = i * ch + c
                    var x = Double(data[idx])
                    sumIn += x * x
                    for (k, f) in filters.enumerated() where channel < state[k].count {
                        let s = state[k][channel]
                        let y = f[0] * x + f[1] * s[0] + f[2] * s[1] - f[3] * s[2] - f[4] * s[3]
                        state[k][channel] = [x, s[0], y, s[2]]
                        x = y
                    }
                    sumOut += x * x
                    count += 1
                    data[idx] = Float(max(-1, min(1, x)))   // never louder than full scale
                }
            }
        }
    }
}

/// Sound settings (shared by the Sound screen and the tap).
final class Sound: ObservableObject {
    static let shared = Sound()
    private let d = UserDefaults.standard
    @Published var enabled: Bool { didSet { d.set(enabled, forKey: "eqOn"); Eq.refresh() } }
    @Published var preset: String { didSet { d.set(preset, forKey: "eqPreset"); if preset != "CUSTOM" { custom = AalapSound.shared.presetGains(key: preset).map { $0.floatValue }; } else { Eq.refresh() } } }
    @Published var custom: [Float] { didSet { d.set(custom, forKey: "eqCustom"); Eq.refresh() } }
    @Published var bass: Int { didSet { d.set(bass, forKey: "bass"); Eq.refresh() } }

    var gains: [Float] { custom }
    /// True when the tap has something to do.
    var active: Bool { (enabled && custom.contains { abs($0) >= 0.05 }) || bass > 0 }

    private init() {
        d.register(defaults: ["eqOn": false, "eqPreset": "FLAT", "bass": 0])
        enabled = d.bool(forKey: "eqOn")
        preset = d.string(forKey: "eqPreset") ?? "FLAT"
        bass = d.integer(forKey: "bass")
        custom = (d.array(forKey: "eqCustom") as? [Float]) ?? [0, 0, 0, 0, 0]
    }
}

enum Eq {
    /// The context of the song that is playing now (settings changes reach it live).
    private static weak var current: EqContext?

    static func refresh() { current?.rebuild() }

    /// An item for [url] with the tap attached when Sound settings need it, else a plain item.
    static func item(for url: URL) async -> (AVPlayerItem, EqContext?) {
        let asset = AVURLAsset(url: url)
        guard Sound.shared.active,
              let track = try? await asset.loadTracks(withMediaType: .audio).first else { return (AVPlayerItem(asset: asset), nil) }
        let ctx = EqContext()
        var callbacks = MTAudioProcessingTapCallbacks(
            version: kMTAudioProcessingTapCallbacksVersion_0,
            clientInfo: Unmanaged.passRetained(ctx).toOpaque(),
            init: { _, clientInfo, storageOut in storageOut.pointee = clientInfo },
            finalize: { tap in Unmanaged<EqContext>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).release() },
            prepare: { tap, _, format in
                let c = Unmanaged<EqContext>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
                c.sampleRate = format.pointee.mSampleRate
                c.channels = Int(format.pointee.mChannelsPerFrame)
                c.rebuild()
            },
            unprepare: nil,
            process: { tap, frames, _, bufferList, framesOut, flagsOut in
                guard MTAudioProcessingTapGetSourceAudio(tap, frames, bufferList, flagsOut, nil, framesOut) == noErr else { return }
                let c = Unmanaged<EqContext>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
                c.process(bufferList, frames: Int(framesOut.pointee))
            }
        )
        var tapRef: MTAudioProcessingTap?
        guard MTAudioProcessingTapCreate(kCFAllocatorDefault, &callbacks, kMTAudioProcessingTapCreationFlag_PostEffects, &tapRef) == noErr, let tap = tapRef else {
            Unmanaged<EqContext>.fromOpaque(callbacks.clientInfo!).release()
            return (AVPlayerItem(asset: asset), nil)
        }
        let params = AVMutableAudioMixInputParameters(track: track)
        params.audioTapProcessor = tap
        let mix = AVMutableAudioMix()
        mix.inputParameters = [params]
        let item = AVPlayerItem(asset: asset)
        item.audioMix = mix
        current = ctx
        return (item, ctx)
    }
}
