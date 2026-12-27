import AVKit
import QuickLook
import SwiftUI

extension View {
    /// Photos open in Quick Look. Videos get their own player, because Quick Look leaves them without a Done button.
    func mediaPreview(_ url: Binding<URL?>) -> some View {
        let isVideo = Rules.isVideo(url.wrappedValue?.lastPathComponent ?? "")
        return quickLookPreview(Binding { isVideo ? nil : url.wrappedValue } set: { if !isVideo { url.wrappedValue = $0 } })
            .fullScreenCover(isPresented: Binding { isVideo } set: { if !$0 { url.wrappedValue = nil } }) {
                if let video = url.wrappedValue { VideoScreen(url: video) }
            }
    }
}

private struct VideoScreen: View {
    @Environment(\.dismiss) private var dismiss
    @State private var player: AVPlayer

    init(url: URL) { _player = State(initialValue: AVPlayer(url: url)) }

    var body: some View {
        NavigationStack {
            VideoPlayer(player: player)
                .background(.black)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
                .navigationTitle("Video").navigationBarTitleDisplayMode(.inline)
        }
        .tint(.green)
        .onAppear {
            // Plays sound even when the phone is on silent.
            try? AVAudioSession.sharedInstance().setCategory(.playback)
            player.play()
        }
        .onDisappear { player.pause() }
    }
}
