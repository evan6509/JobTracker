import AVFoundation
import SwiftUI
import UniformTypeIdentifiers

/// Asks for the camera, and explains where to allow it if it was refused.
@MainActor
func cameraAllowed(_ store: Store) async -> Bool {
    guard UIImagePickerController.isSourceTypeAvailable(.camera) else {
        store.message = "This device has no camera."
        return false
    }
    if await AVCaptureDevice.requestAccess(for: .video) { return true }
    store.message = "JobTracker can't use the camera. Allow it in Settings, under Apps, JobTracker."
    return false
}

struct CameraButton: View {
    @EnvironmentObject private var store: Store
    @State private var open = false
    var title = "Take photo"
    /// Set this to allow videos as well.
    var onVideo: ((URL) async -> Void)?
    let onPhoto: (Data) async -> Void

    var body: some View {
        Button(title, systemImage: "camera") { Task { if await cameraAllowed(store) { open = true } } }
            .fullScreenCover(isPresented: $open) { Camera(onPhoto: onPhoto, onVideo: onVideo).ignoresSafeArea() }
    }
}

private struct Camera: UIViewControllerRepresentable {
    let onPhoto: (Data) async -> Void
    let onVideo: ((URL) async -> Void)?
    @Environment(\.dismiss) private var dismiss

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        if onVideo != nil {
            picker.mediaTypes = [UTType.image.identifier, UTType.movie.identifier]
            picker.videoQuality = .typeHigh
        }
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIImagePickerController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(self) }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let camera: Camera
        init(_ camera: Camera) { self.camera = camera }

        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            if let jpeg = (info[.originalImage] as? UIImage)?.jpegData(compressionQuality: 0.9) { Task { await camera.onPhoto(jpeg) } }
            if let video = info[.mediaURL] as? URL, let onVideo = camera.onVideo, let kept = try? keepTemporarily(video, moving: true) { Task { await onVideo(kept) } }
            camera.dismiss()
        }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { camera.dismiss() }
    }
}
