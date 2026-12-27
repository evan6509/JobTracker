import AVKit
import SwiftUI

/// The copy of a video that goes on a client's page: H.264 at up to 720p, which every browser plays, without the location.
enum ClientVideo {
    static let maxSeconds = 100.0
    static let maxBytes = 26_214_400

    static func isTooLong(_ url: URL) async -> Bool { await seconds(url) > maxSeconds + 1 }
    static func seconds(_ url: URL) async -> Double { (try? await AVURLAsset(url: url).load(.duration).seconds) ?? 0 }

    /// Very busy videos can come out too big at full size, so those are tried again with a smaller picture.
    static func make(_ source: URL) async throws -> Data {
        for height in [720.0, 480, 360] {
            let data = try await encode(source, height: height)
            if data.count <= maxBytes { return data }
        }
        throw APIError("A video in this update is too long to send. Edit the update to trim it or leave it out.", status: 413)
    }

    private static func encode(_ source: URL, height: CGFloat) async throws -> Data {
        let failed = APIError("A video in this update couldn't be prepared.")
        let copy = URL.temporaryDirectory.appending(path: UUID().uuidString + ".mp4")
        defer { try? FileManager.default.removeItem(at: copy) }
        let asset = AVURLAsset(url: source)
        guard let picture = try await asset.loadTracks(withMediaType: .video).first else { throw failed }
        let sound = try await asset.loadTracks(withMediaType: .audio).first
        let (size, transform) = try await picture.load(.naturalSize, .preferredTransform)
        let scale = min(1, height * 16 / 9 / max(size.width, size.height), height / min(size.width, size.height))
        let even = { (side: CGFloat) in Int(side * scale / 2) * 2 }

        let reader = try AVAssetReader(asset: asset), writer = try AVAssetWriter(outputURL: copy, fileType: .mp4)
        writer.shouldOptimizeForNetworkUse = true
        var tracks = [Track(
            from: AVAssetReaderTrackOutput(track: picture, outputSettings: [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange]),
            to: AVAssetWriterInput(mediaType: .video, outputSettings: [
                AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: even(size.width), AVVideoHeightKey: even(size.height),
                AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: 1_700_000, AVVideoProfileLevelKey: AVVideoProfileLevelH264HighAutoLevel],
            ]))]
        tracks[0].to.transform = transform
        if let sound {
            tracks.append(Track(
                from: AVAssetReaderTrackOutput(track: sound, outputSettings: [AVFormatIDKey: kAudioFormatLinearPCM]),
                to: AVAssetWriterInput(mediaType: .audio, outputSettings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVNumberOfChannelsKey: 1, AVSampleRateKey: 44_100, AVEncoderBitRateKey: 96_000])))
        }
        for track in tracks {
            guard reader.canAdd(track.from), writer.canAdd(track.to) else { throw failed }
            reader.add(track.from)
            writer.add(track.to)
        }
        guard reader.startReading(), writer.startWriting() else { throw failed }
        writer.startSession(atSourceTime: .zero)
        await withTaskGroup(of: Void.self) { group in for track in tracks { group.addTask { await track.copy() } } }
        guard reader.status == .completed else {
            writer.cancelWriting()
            throw failed
        }
        await writer.finishWriting()
        guard writer.status == .completed else { throw failed }
        return try Data(contentsOf: copy)
    }

    private struct Track: @unchecked Sendable {
        let from: AVAssetReaderTrackOutput
        let to: AVAssetWriterInput

        func copy() async {
            await withCheckedContinuation { done in
                to.requestMediaDataWhenReady(on: DispatchQueue(label: "video copy")) {
                    while to.isReadyForMoreMediaData {
                        guard let part = from.copyNextSampleBuffer(), to.append(part) else {
                            to.markAsFinished()
                            return done.resume()
                        }
                    }
                }
            }
        }
    }
}

/// Picks which part of a long video to keep. Apple's own trimming screen isn't available on every device.
struct VideoTrimmer: View {
    let url: URL
    /// The part to keep, or nil when cancelled.
    let done: (CMTimeRange?) -> Void
    @State private var player: AVPlayer?
    @State private var length = 0.0
    @State private var start = 0.0

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                VideoPlayer(player: player)
                if length > ClientVideo.maxSeconds {
                    Text("Keeping \(clock(start)) to \(clock(start + ClientVideo.maxSeconds)) of \(clock(length))").font(.headline).monospacedDigit()
                    Slider(value: $start, in: 0...(length - ClientVideo.maxSeconds)) { Text("Start of the part to keep") }
                        .accessibilityValue(clock(start))
                    Text("Drag to choose where it starts.").font(.footnote).foregroundStyle(.secondary)
                }
            }
            .padding()
            .navigationTitle("Trim video")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { done(nil) } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Keep this part") {
                        done(CMTimeRange(start: time(start), duration: time(ClientVideo.maxSeconds)))
                    }
                    .disabled(length == 0)
                }
            }
        }
        .task {
            player = AVPlayer(url: url)
            length = await ClientVideo.seconds(url)
        }
        .onChange(of: start) { player?.seek(to: time(start), toleranceBefore: .zero, toleranceAfter: .zero) }
        .onDisappear { player?.pause() }
    }

    private func time(_ seconds: Double) -> CMTime { CMTime(seconds: seconds, preferredTimescale: 600) }
    private func clock(_ seconds: Double) -> String { Duration.seconds(seconds.rounded()).formatted(.time(pattern: .minuteSecond)) }
}
