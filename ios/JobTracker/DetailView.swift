import AVFoundation
import EventKitUI
import QuickLook
import SwiftUI

struct DetailView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var server: Server
    @Environment(\.dismiss) private var dismiss
    @AppStorage("shareQR") private var shareQR = true
    @AppStorage("sharePDF") private var sharePDF = true
    let id: String
    @State private var completing = false
    @State private var sharing = false
    @State private var showing: Sheet?
    @State private var photo: URL?

    private enum Sheet: String, Identifiable {
        case qr, pdf, calendar
        var id: String { rawValue }
    }

    var body: some View {
        if let job = store.data.jobs.first(where: { $0.id == id }) { content(job) } else {
            ContentUnavailableView("This job isn't here anymore", systemImage: "hammer")
        }
    }

    private func content(_ job: Job) -> some View {
        List {
            Group {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        if store.data.shows(id, .status) { StateBadge(state: job.state) }
                        Text(job.label).font(.title2.bold())
                        CompanyBadge(id: id).font(.subheadline)
                        if store.data.isCompany(id) && store.data.company?.canEdit == false { Label("View only", systemImage: "eye").font(.subheadline) }
                    }
                    if !store.data.conflicts(id).isEmpty { NavigationLink("Choose what to keep") { SettleView(id: id) } }
                    if store.data.company?.canEdit == true && !store.data.isCompany(id) { Button("Share with company", systemImage: "person.2") { sharing = true } }
                    if store.data.canEdit(id, .status) { switch job.state {
                    case .planned: Button("Activate", systemImage: "play.fill") { store.activate(id) }
                    case .active: Button("Move to Planning", systemImage: "pause") { store.change { $0.setState(id, .planned) } }
                    case .completed: Button("Restore to Planning", systemImage: "arrow.uturn.backward") { store.change { $0.setState(id, .planned) } }
                    } }
                    if job.state != .completed && store.data.canEdit(id, .status) { Button("Mark completed", systemImage: "checkmark") { completing = true } }
                }
                if server.password != nil || store.data.pages[id]?.logs.isEmpty == false { UpdatesSection(id: id, photo: $photo) }
                JobToolsSection(job: job)
                section("Clients", 0, .clients) {
                    ForEach(job.clients.filter { !$0.isBlank }) { person in
                        Text(person.name)
                        if !person.phone.isBlank { CallLink(phone: person.phone) }
                    }
                }
                section("Job site", 1, .site) {
                    text(job.address, "No address yet")
                    if !job.address.isBlank { NavigateLink(address: job.address) }
                }
                section("Schedule", 2, .schedule) {
                    Text(job.scheduleSummary)
                    if job.calendarRange != nil { Button("Add to calendar", systemImage: "calendar.badge.plus") { showing = .calendar } }
                }
                section("Work details", 3, .work) { text(job.description, "No details yet") }
                section("Materials", 4, .inventory) {
                    if job.inventory.isEmpty { Text("No items planned").foregroundStyle(.secondary) }
                    ForEach(job.inventory.filter { !$0.name.isBlank }) { item in
                        VStack(alignment: .leading, spacing: 2) {
                            LabeledContent("\(item.quantity.isBlank ? "1" : item.quantity) × \(item.name)", value: item.priceText.isBlank ? "" : Price.display(item.priceText))
                            if !item.notes.isBlank { Text(item.notes).font(.subheadline).foregroundStyle(.secondary) }
                        }
                    }
                    if !store.data.shows(id, .prices) { LabeledContent("Prices", value: "Hidden by your boss") }
                    if job.hasPrices { LabeledContent("Total of entered prices", value: Price.money(job.total)).fontWeight(.semibold) }
                }
                section("External contractors", 5, .workers) {
                    if job.workers.isEmpty { Text("None added").foregroundStyle(.secondary) }
                    ForEach(job.workers) { worker in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(worker.name.isBlank ? "Unnamed contractor" : worker.name)
                            if !worker.work.isBlank { Text(worker.work).font(.subheadline).foregroundStyle(.secondary) }
                        }
                        if !worker.phone.isBlank { CallLink(phone: worker.phone) }
                    }
                }
                section("Photos and videos", 6, .photos) {
                    if job.photos.isEmpty { Text("No photos or videos yet").foregroundStyle(.secondary) } else { PhotoStrip(photos: job.photos, showing: $photo).id(store.photosArrived) }
                    if store.data.isCompany(id) {
                        if job.photos.contains(where: Rules.isVideo) { Text("Videos: Only on this phone").font(.subheadline).foregroundStyle(.secondary) }
                        if job.photos.contains(where: { !Rules.isVideo($0) && !FileManager.default.fileExists(atPath: Store.url($0).path) }) { Text("Photo still uploading").font(.subheadline).foregroundStyle(.secondary) }
                    }
                }
            }
            .glassRows()
        }
        .backdrop()
        .navigationTitle(job.label)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            Menu("Share job", systemImage: "square.and.arrow.up") {
                if shareQR { Button("QR code", systemImage: "qrcode") { showing = .qr } }
                if sharePDF { Button("PDF", systemImage: "doc.richtext") { showing = .pdf } }
            }
        }
        .mediaPreview($photo)
        .sheet(item: $showing) { sheet in
            switch sheet {
            case .qr: ShareQRView(job: job)
            case .pdf: PDFOptionsView(job: job)
            case .calendar: CalendarEvent(job: job).ignoresSafeArea()
            }
        }
        .alert("Share with company?", isPresented: $sharing) {
            Button("Share with company") { store.change { $0.share([id]) } }
            Button("Cancel", role: .cancel) {}
        } message: { Text(store.data.hiddenText([job]) ?? "Boss phones will see it, and any phones they choose.") }
        .alert("Mark job completed?", isPresented: $completing) {
            Button("Complete") {
                store.change { $0.setState(id, .completed) }
                dismiss()
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text("It will move to History and can be restored later." + store.data.toolsLeft(at: id)) }
    }

    private func text(_ value: String, _ empty: String) -> some View {
        Text(value.isBlank ? empty : value).foregroundStyle(value.isBlank ? .secondary : .primary).textSelection(.enabled)
    }

    private func section(_ title: String, _ index: Int, _ field: SyncField, @ViewBuilder content: () -> some View) -> some View {
        Section { if store.data.shows(id, field) { content() } else { Text("Hidden by your boss").foregroundStyle(.secondary) } } header: {
            HStack {
                Text(title)
                Spacer()
                if store.data.canEdit(id, field) || (index == 0 && store.data.canEdit(id, .name)) { Button("Edit") { store.editor = EditorTarget(id: id, section: index) }.font(.subheadline).textCase(nil)
                    .accessibilityLabel("Edit \(title.lowercased())") }
            }
        }
    }
}

struct PhotoStrip: View {
    let photos: [String]
    @Binding var showing: URL?

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack {
                ForEach(Array(photos.enumerated()), id: \.offset) { index, name in
                    Button { showing = Store.url(name) } label: { SavedPhoto(name: name) }
                        .buttonStyle(.plain).accessibilityLabel("\(Rules.isVideo(name) ? "Video" : "Photo") \(index + 1)")
                }
            }
        }
    }
}

struct SavedPhoto: View {
    let name: String
    var size: CGFloat = 88
    @State private var image: UIImage?
    @State private var missing = false

    var body: some View {
        Group {
            if let image { Image(uiImage: image).resizable().scaledToFill() } else if missing { Image(systemName: "photo.badge.exclamationmark").foregroundStyle(.secondary) } else { Color.clear }
        }
        .frame(width: size, height: size)
        .background(.quaternary)
        .overlay { if Rules.isVideo(name) { Image(systemName: "play.fill").foregroundStyle(.white).shadow(radius: 3).padding(10).glass(clear: true, in: Circle()) } }
        .clipShape(RoundedRectangle(cornerRadius: 10)).contentShape(Rectangle())
        .task(id: name) {
            if Rules.isVideo(name) {
                let frames = AVAssetImageGenerator(asset: AVURLAsset(url: Store.url(name)))
                frames.appliesPreferredTrackTransform = true
                frames.maximumSize = CGSize(width: 400, height: 400)
                image = (try? await frames.image(at: .zero).image).map { UIImage(cgImage: $0) }
            } else {
                image = await UIImage(contentsOfFile: Store.url(name).path)?.byPreparingThumbnail(ofSize: CGSize(width: 400, height: 400))
            }
            missing = image == nil
        }
    }
}

/// Apple's own event editor. It saves the event without giving the app access to the calendar.
struct CalendarEvent: UIViewControllerRepresentable {
    let job: Job
    @Environment(\.dismiss) private var dismiss

    func makeUIViewController(context: Context) -> EKEventEditViewController {
        let events = EKEventStore()
        let event = EKEvent(eventStore: events)
        event.title = job.label
        event.location = job.address
        event.notes = job.description
        if let range = job.calendarRange {
            event.isAllDay = range.allDay
            event.startDate = range.start
            event.endDate = range.end
            if !range.allDay { event.timeZone = job.zone }
        }
        let editor = EKEventEditViewController()
        editor.eventStore = events
        editor.event = event
        editor.editViewDelegate = context.coordinator
        return editor
    }

    func updateUIViewController(_ controller: EKEventEditViewController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator { dismiss() } }

    final class Coordinator: NSObject, EKEventEditViewDelegate {
        let done: () -> Void
        init(_ done: @escaping () -> Void) { self.done = done }
        func eventEditViewController(_ controller: EKEventEditViewController, didCompleteWith action: EKEventEditViewAction) { done() }
    }
}
