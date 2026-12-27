import PDFKit
import SwiftUI

struct PDFOptions {
    struct Picture: Identifiable {
        let name: String
        var caption: String
        var included = true
        var id: String { name }
    }
    var clients = true, site = true, schedule = true, work = true
    var materials = false, prices = false, workers = false, phones = false
    var photos: [Picture]

    init(_ job: Job) { photos = job.photos.filter { !Rules.isVideo($0) }.enumerated().map { Picture(name: $1, caption: "Reference photo \($0 + 1)") } }
}

struct PDFOptionsView: View {
    @Environment(\.dismiss) private var dismiss
    @AppStorage("companyName") private var company = ""
    let job: Job
    @State private var options: PDFOptions
    @State private var made: URL?
    @State private var error: String?

    init(job: Job) {
        self.job = job
        _options = State(initialValue: PDFOptions(job))
    }

    private var badPrices: Bool { options.materials && options.prices && job.inventory.contains { !Price.valid($0.priceText) } }

    var body: some View {
        NavigationStack {
            Form {
                Section("Include in the PDF") {
                    Toggle("Client names", isOn: $options.clients)
                    Toggle("Job site", isOn: $options.site)
                    Toggle("Schedule", isOn: $options.schedule)
                    Toggle("Work details", isOn: $options.work)
                }
                Section {
                    Toggle("Materials", isOn: $options.materials)
                    if options.materials { Toggle("Material prices", isOn: $options.prices) }
                    Toggle("External contractors", isOn: $options.workers)
                    Toggle("Phone numbers", isOn: $options.phones)
                } header: { Text("Additional details") } footer: {
                    if badPrices { Text("Check material prices in the job before including them.").foregroundStyle(.red) } else {
                        Text("Prices are only included when you turn on Material prices. Phone numbers are for the people you include.")
                    }
                }
                ForEach($options.photos) { $photo in
                    Section {
                        Toggle(isOn: $photo.included) { SavedPhoto(name: photo.name) }.accessibilityLabel(photo.caption)
                        if photo.included { TextField("Caption", text: $photo.caption, axis: .vertical).lineLimit(1...3) }
                    }
                }
            }
            .navigationTitle("PDF")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Preview") {
                        do { made = try JobPDF.make(job, options, company: company) } catch { self.error = error.localizedDescription }
                    }.disabled(badPrices)
                }
            }
            .onChange(of: options.materials) { _, on in if !on { options.prices = false } }
            .errorAlert($error)
            .navigationDestination(item: $made) { url in
                PDFPreview(url: url).ignoresSafeArea(edges: .bottom).navigationTitle("Preview").toolbar { ShareLink(item: url) }
            }
        }
    }
}

private struct PDFPreview: UIViewRepresentable {
    let url: URL
    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.autoScales = true
        view.document = PDFDocument(url: url)
        return view
    }
    func updateUIView(_ view: PDFView, context: Context) {}
}
