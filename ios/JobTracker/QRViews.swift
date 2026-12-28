import CoreImage.CIFilterBuiltins
import SwiftUI
import VisionKit

struct ShareQRView: View {
    @Environment(\.dismiss) private var dismiss
    let job: Job
    @State private var prices = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if prices && job.inventory.contains(where: { !Price.valid($0.priceText) }) {
                        Text("Check material prices in the job before including them.").foregroundStyle(.red)
                    } else if let image = code {
                        Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                            .padding().background(.white, in: RoundedRectangle(cornerRadius: 12)).accessibilityLabel("Job QR code")
                    } else {
                        Text("This job is too large for a QR code. Shorten the description or contractor details, then try again.").foregroundStyle(.red)
                    }
                    Toggle("Include material prices", isOn: $prices)
                } header: { Text("Show this code to another JobTracker user, on Android or iPhone.").textCase(nil) } footer: {
                    Text("Works offline. Includes client contacts, address, schedule, work details, materials and contractors, but not photos, videos or client updates. Anyone who scans it can read those details. It's a snapshot: it doesn't expire, and later edits won't reach copies.")
                }
            }
            .navigationTitle("Share \(job.label)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
    }

    private var code: UIImage? {
        guard let text = try? JobCode.make(job, prices: prices), text.utf8.count <= JobCode.maxBytes else { return nil }
        return qrImage(text)
    }
}

func qrImage(_ text: String) -> UIImage? {
    let filter = CIFilter.qrCodeGenerator()
    filter.message = Data(text.utf8)
    filter.correctionLevel = "M"
    guard let output = filter.outputImage, let image = CIContext().createCGImage(output, from: output.extent) else { return nil }
    return UIImage(cgImage: image)
}

/// Scans another phone's code, then shows the job before anything is saved.
struct ScanView: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @State private var ready = false
    @State private var found: (job: Job, source: String)?
    @State private var wrongCode = false

    var body: some View {
        NavigationStack {
            Group {
                if let found { ImportPreview(job: found.job, source: found.source) } else if ready {
                    Scanner { text in
                        found = JobCode.read(text)
                        wrongCode = found == nil
                    }
                    .ignoresSafeArea(edges: .bottom)
                    .overlay(alignment: .bottom) {
                        Text(wrongCode ? "This is not a valid JobTracker QR code." : "Point the camera at a JobTracker QR code.")
                            .padding().glass(in: Capsule()).padding()
                    }
                } else { ContentUnavailableView("The camera isn't available", systemImage: "qrcode.viewfinder") }
            }
            .navigationTitle(found == nil ? "Scan job" : "Import preview")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .sheetMessages(store)
        .task { ready = await cameraAllowed(store) && DataScannerViewController.isSupported }
    }
}

struct Scanner: UIViewControllerRepresentable {
    static var isSupported: Bool { DataScannerViewController.isSupported }
    let onCode: (String) -> Void

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])], isHighlightingEnabled: true)
        scanner.delegate = context.coordinator
        try? scanner.startScanning()
        return scanner
    }

    func updateUIViewController(_ controller: DataScannerViewController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(onCode) }

    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let onCode: (String) -> Void
        init(_ onCode: @escaping (String) -> Void) { self.onCode = onCode }
        func dataScanner(_ scanner: DataScannerViewController, didAdd items: [RecognizedItem], allItems: [RecognizedItem]) {
            for case .barcode(let code) in items { if let text = code.payloadStringValue { onCode(text) } }
        }
    }
}

private struct ImportPreview: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    let job: Job
    let source: String

    private var duplicate: Bool { store.data.jobs.contains { $0.importedSource == source } }

    var body: some View {
        List {
            Section {
                Text(job.label).font(.title2.bold())
                if duplicate { Label("You already imported this exact code. Importing it again makes another copy.", systemImage: "exclamationmark.triangle").foregroundStyle(Color.planning) }
            }
            row("Clients", people(job.clients))
            row("Address", job.address)
            row("Schedule", job.scheduleSummary)
            row("Work details", job.description)
            row("Materials", job.inventory.filter { !$0.name.isBlank }.map(\.summary).joined(separator: "\n"))
            row("External contractors", people(job.workers))
            Section {
                Button(duplicate ? "Import another copy" : "Import as planned") {
                    let id = store.change { $0.importCopy(job, source: source) }
                    dismiss()
                    store.open(id)
                }
            } footer: { Text("Photos and videos are not included. This will be a planned job and won't change your active job.") }
        }
    }

    private func people(_ list: [Person]) -> String {
        list.map { [$0.name, $0.work, Phone.display($0.phone)].filter { !$0.isBlank }.joined(separator: " · ") }.joined(separator: "\n")
    }
    private func row(_ title: String, _ value: String) -> some View { Section(title) { Text(value.isBlank ? "Not set" : value) } }
}
