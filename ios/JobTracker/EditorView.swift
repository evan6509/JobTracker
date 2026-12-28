import PhotosUI
import SwiftUI

/// Edits a draft or a saved job in place. Every change is saved as it's made.
struct EditorView: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @AppStorage("appearance") private var look = Look.system
    let target: EditorTarget
    @State private var section: Int
    @State private var problem: String?
    @State private var decided = false
    @State private var keepPrivate = false
    @State private var askingAbout: Next?
    @State private var acceptedStart: String?
    @State private var clearedEnd = false
    @State private var picked: [PhotosPickerItem] = []
    @State private var importing = false
    @State private var photo: URL?

    private enum Next { case section(Int), finish }
    private static let fields: [SyncField] = [.clients, .site, .schedule, .work, .inventory, .workers, .photos]
    @State private var warning: String?

    static let sections = ["Clients", "Job site", "Schedule", "Work details", "Materials", "Contractors", "Photos & videos", "Review"]
    private static let hints = [
        "Add the people this job is for. Only a client name is required.",
        "Add the address where the work will happen.",
        "Set the dates and an optional start time.",
        "Describe the work, the plan, and anything to keep in mind.",
        "Keep materials and other job purchases in one place. Prices are optional and only shared when you choose to include them.",
        "Add any external contractors on this job and their assigned work.",
        "Keep site, material and progress pictures together. Photos and videos are saved with this job on this iPhone. QR codes and PDFs don't include videos.",
        "Check the details. Tap a section to make changes.",
    ]

    init(target: EditorTarget) {
        self.target = target
        _section = State(initialValue: target.section)
    }

    private var id: String { target.id }
    private var job: Job { store.data.find(id) ?? Job() }
    private var isDraft: Bool { store.data.drafts.contains { $0.id == id } }
    private var startKey: String { "\(job.startDate)|\(job.startTime)|\(job.timeZone)" }
    private var pastStart: Bool { job.startIsPast() && acceptedStart != startKey }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                sectionBar
                TabView(selection: $section) {
                    ForEach(Self.sections.indices, id: \.self) { index in page(index).tag(index) }
                }
                .tabViewStyle(.page(indexDisplayMode: .never))
                Button { finish() } label: { Text(isDraft ? "Create job" : "Done").frame(maxWidth: .infinity) }
                    .mainButton().controlSize(.large).padding()
            }
            .backdrop()
            .navigationTitle(isDraft ? "Create job" : "Edit job")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(isDraft ? "Save & exit" : "Close") { dismiss() } }
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("Done") { hideKeyboard() }
                }
            }
        }
        .tint(look.accent)
        .preferredColorScheme(look.scheme)
        .mediaPreview($photo)
        .sheetMessages(store)
        .onAppear { if !isDraft { acceptedStart = startKey } }
        .onChange(of: section) { old, new in
            hideKeyboard()
            if allowed(from: old, to: new) {
                if isDraft { store.change { $0.draftSteps[id] = new } }
            } else { section = old }
        }
        .onChange(of: job.updatedAt) { problem = nil }
        .alert("Start is in the past", isPresented: present($askingAbout), presenting: askingAbout) { next in
            Button("Continue anyway") {
                acceptedStart = startKey
                switch next {
                case .section(let index): section = index
                case .finish: finish()
                }
            }
            Button("Go back", role: .cancel) {}
        } message: { _ in Text("\(job.scheduleSummary) is in the past. Use this start anyway?") }
        .alert("Share with company?", isPresented: present($warning), presenting: warning) { _ in
            Button("Share with company") { (decided, keepPrivate) = (true, false); finish() }
            Button("Only on this phone") { (decided, keepPrivate) = (true, true); finish() }
            Button("Cancel", role: .cancel) {}
        } message: { Text($0) }
        .onChange(of: picked) { _, items in
            guard !items.isEmpty else { return }
            picked = []
            importing = true
            Task {
                attach(await store.add(items, pixels: 2400))
                importing = false
            }
        }
    }

    private var sectionBar: some View {
        ScrollViewReader { bar in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack {
                    ForEach(Self.sections.indices, id: \.self) { index in
                        Button(Self.sections[index]) { withAnimation { section = index } }
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, 12).padding(.vertical, 7)
                            .foregroundStyle(index == section ? Color.white : Color.primary)
                            .glass(index == section ? look.fill : nil, clear: index != section, interactive: true, in: Capsule())
                            .accessibilityAddTraits(index == section ? .isSelected : [])
                            .id(index)
                    }
                }
                .padding(.horizontal).padding(.vertical, 8)
            }
            .onChange(of: section, initial: true) { _, index in withAnimation { bar.scrollTo(index, anchor: .center) } }
        }
    }

    // MARK: Moving on

    private func allowed(from old: Int, to new: Int) -> Bool {
        guard new > old else { return true }
        if old == 0 && store.data.canEdit(id, .clients) && job.clients.allSatisfy({ $0.name.isBlank }) {
            problem = "Enter at least one client name."
            return false
        }
        if old == 2 {
            if job.scheduleProblem != nil { return false }
            if pastStart {
                askingAbout = .section(new)
                return false
            }
        }
        return true
    }

    private func finish() {
        hideKeyboard()
        // Hidden or view-only parts aren't this phone's to fix.
        if let found = job.problem, found.section > 6 || store.data.canEdit(id, Self.fields[found.section]) {
            section = found.section
            // Moving to the section clears nothing, so the message is still there when it opens.
            problem = found.message
        } else if pastStart {
            askingAbout = .finish
        } else {
            if isDraft {
                if store.data.company?.canEdit == true && !decided, let text = store.data.hiddenText([job]) { return warning = text }
                let share = store.data.company?.canEdit == true && !keepPrivate
                let suggest = !store.data.jobs.contains { $0.state == .active }
                store.change {
                    $0.finishDraft(id)
                    if share { $0.share([id]) }
                }
                store.open(id)
                if suggest {
                    // The question can only appear once this screen has gone.
                    Task {
                        try? await Task.sleep(for: .seconds(0.7))
                        store.activating = id
                    }
                }
            }
            dismiss()
        }
    }

    private func attach(_ names: [String]) {
        store.change { $0.update(id) { $0.photos += names } }
        store.discard(names)
    }

    // MARK: Sections

    private func page(_ index: Int) -> some View {
        let job = store.binding(id)
        return Form {
            Group {
                if let problem, index == section { Section { Label(problem, systemImage: "exclamationmark.circle").foregroundStyle(.red) } }
                if index < 7 && !store.data.canEdit(id, Self.fields[index]) && !(index == 0 && store.data.canEdit(id, .name)) {
                    Section { Text(store.data.shows(id, Self.fields[index]) ? "View only" : "Hidden by your boss").foregroundStyle(.secondary) }
                } else { switch index {
                case 0: clients(job)
                case 1: Section { AddressField(address: job.address, isShown: section == 1) } footer: { Text(Self.hints[1]) }
                case 2: schedule(job)
                case 3: Section { TextField("What needs to be done?", text: job.description, axis: .vertical).lineLimit(7...) } footer: { Text(Self.hints[3]) }
                case 4: materials(job)
                case 5: workers(job)
                case 6: photos(job)
                default: review
                } }
            }
            .glassRows()
        }
        .scrollContentBackground(.hidden)
        .scrollDismissesKeyboard(.interactively)
    }

    @ViewBuilder private func clients(_ job: Binding<Job>) -> some View {
        if store.data.canEdit(id, .name) { Section { TextField("Job title (optional)", text: job.title) } footer: { Text("Leave blank to use the first client's name. \(Self.hints[0])") } }
        if !store.data.canEdit(id, .clients) { Section("Clients") { Text("Hidden by your boss").foregroundStyle(.secondary) } } else {
        ForEach(job.clients) { $person in
            Section {
                PersonFields(person: $person, isWorker: false)
                if job.wrappedValue.clients.count > 1 { removeButton("Remove client") { job.wrappedValue.clients.removeAll { $0.id == person.id } } }
            } header: { Text("Client") }
        }
        Button("Add another client", systemImage: "plus") { job.wrappedValue.clients.append(Person()) }
        }
    }

    @ViewBuilder private func schedule(_ job: Binding<Job>) -> some View {
        let zone = job.wrappedValue.zone
        Section {
            optionalDate("Start date", job.wrappedValue.startDay, .date, zone) { date in
                let hadEnd = !job.wrappedValue.endDate.isBlank
                // A first start date is read in the phone's zone, which the job then keeps.
                job.wrappedValue.setStartDay(date.map { Job.dayText($0, in: job.wrappedValue.startDate.isBlank ? .current : zone) } ?? "")
                clearedEnd = hadEnd && job.wrappedValue.endDate.isBlank
            }
            if let start = job.wrappedValue.startDay {
                optionalDate("End date", job.wrappedValue.endDay, .date, zone, from: start) { date in
                    job.wrappedValue.endDate = date.map { Job.dayText($0, in: zone) } ?? ""
                    clearedEnd = false
                }
                optionalDate("Start time", job.wrappedValue.startTime.isBlank ? nil : job.wrappedValue.start, .hourAndMinute, zone) { date in
                    job.wrappedValue.startTime = date.map { Job.timeText($0, in: zone) } ?? ""
                }
            }
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                Text(Self.hints[2])
                if clearedEnd { Text("End date cleared because it came before the new start date.") }
                if !job.wrappedValue.startDate.isBlank { Text("Time zone: \(job.wrappedValue.timeZone)") }
                if let problem = job.wrappedValue.scheduleProblem { Text(problem).foregroundStyle(.red) }
                if pastStart { Text("This start is in the past. You'll be asked to confirm it before continuing.").foregroundStyle(Color.planning) }
            }
        }
    }

    @ViewBuilder private func optionalDate(_ title: String, _ value: Date?, _ parts: DatePickerComponents, _ zone: TimeZone, from earliest: Date = .distantPast,
                                           set: @escaping (Date?) -> Void) -> some View {
        if let value {
            HStack {
                DatePicker(title, selection: Binding { value } set: { set($0) }, in: earliest..., displayedComponents: parts).environment(\.timeZone, zone)
                Button("Clear \(title.lowercased())", systemImage: "xmark.circle.fill") { set(nil) }
                    .labelStyle(.iconOnly).buttonStyle(.borderless).foregroundStyle(.secondary)
            }
        } else {
            Button("Add \(title.lowercased())", systemImage: parts == .date ? "calendar" : "clock") { set(max(Date(), earliest)) }
        }
    }

    @ViewBuilder private func materials(_ job: Binding<Job>) -> some View {
        Section {} footer: { Text(Self.hints[4]) }
        ForEach(job.inventory) { $item in
            Section {
                TextField("Item name", text: $item.name)
                LabeledContent("Quantity") { TextField("1", text: $item.quantity).multilineTextAlignment(.trailing) }
                if !store.data.canEdit(id, .prices) { LabeledContent("Price", value: "Hidden by your boss") } else { LabeledContent("Price") {
                    TextField("Optional", text: Binding { item.priceText } set: { item.price = $0 }).keyboardType(.decimalPad).multilineTextAlignment(.trailing)
                } }
                TextField("Notes (optional)", text: $item.notes, axis: .vertical)
                removeButton("Remove item") { job.wrappedValue.inventory.removeAll { $0.id == item.id } }
            } footer: {
                if Price.valid(item.priceText) { Text("The price is for this whole entry, including its quantity.") } else {
                    Text("Enter a price of zero or more, with up to two decimal places.").foregroundStyle(.red)
                }
            }
        }
        Section {
            Button("Add item", systemImage: "plus") { job.wrappedValue.inventory.append(Material()) }
            if job.wrappedValue.hasPrices { LabeledContent("Total of entered prices", value: Price.money(job.wrappedValue.total)).fontWeight(.semibold) }
        }
    }

    @ViewBuilder private func workers(_ job: Binding<Job>) -> some View {
        Section {} footer: { Text(Self.hints[5]) }
        ForEach(job.workers) { $person in
            Section("Contractor") {
                PersonFields(person: $person, isWorker: true)
                removeButton("Remove contractor") { job.wrappedValue.workers.removeAll { $0.id == person.id } }
            }
        }
        Button("Add contractor", systemImage: "plus") { job.wrappedValue.workers.append(Person()) }
    }

    @ViewBuilder private func photos(_ job: Binding<Job>) -> some View {
        Section {
            CameraButton(title: "Take photo or video", onVideo: { video in
                importing = true
                if let name = await store.addVideo(video) { attach([name]) } else { store.message = "That video could not be added." }
                importing = false
            }) { data in if let name = await store.add(data, pixels: 2400) { attach([name]) } }
            PhotosPicker(selection: $picked, matching: .any(of: [.images, .videos])) { Label("Choose photos or videos", systemImage: "photo.on.rectangle") }
            if importing { HStack { ProgressView(); Text("Adding. Long videos take a while.").foregroundStyle(.secondary) } }
        } footer: { Text(Self.hints[6]) }
        if !job.wrappedValue.photos.isEmpty {
            Section(Rules.mediaCount(job.wrappedValue.photos)) {
                PhotoRows(photos: job.wrappedValue.photos, showing: $photo) { name in
                    job.wrappedValue.photos.removeAll { $0 == name }
                    store.discard([name])
                }
            }
        }
    }

    private var review: some View {
        Section {
            ForEach(0..<7) { index in
                Button { withAnimation { section = index } } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(Self.sections[index]).font(.headline).foregroundStyle(Color.primary)
                        Text(summary(index)).font(.subheadline).foregroundStyle(Color.secondary).lineLimit(3)
                    }
                }
            }
        } header: { Text(job.label) } footer: { Text(Self.hints[7]) }
    }

    private func summary(_ index: Int) -> String {
        func or(_ text: String, _ empty: String) -> String { text.isBlank ? empty : text }
        if index < 7 && !store.data.shows(id, Self.fields[index]) { return "Hidden by your boss" }
        switch index {
        case 0: return or(job.clients.map(\.name).filter { !$0.isBlank }.joined(separator: ", "), "Add at least one client")
        case 1: return or(job.address, "Address not set")
        case 2: return job.scheduleSummary
        case 3: return or(job.description, "Description not added")
        case 4: return or(job.inventory.map(\.summary).joined(separator: "\n"), "No items added")
        case 5: return or(job.workers.map { or($0.name, "Unnamed contractor") }.joined(separator: ", "), "No contractors added")
        default: return Rules.mediaCount(job.photos) + " attached"
        }
    }

    private func removeButton(_ title: String, _ action: @escaping () -> Void) -> some View {
        Button(title, role: .destructive) { withAnimation { action() } }
    }

    private func hideKeyboard() { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil) }
}

private struct PersonFields: View {
    @Binding var person: Person
    let isWorker: Bool

    var body: some View {
        TextField("Name", text: $person.name).textContentType(.name)
        if person.name.isBlank && !person.isBlank { warning("Name required for this entry.") }
        TextField("Phone (optional)", text: Binding { Phone.display(person.phone) } set: { person.phone = Phone.stored($0) }).keyboardType(.phonePad)
        if !Phone.valid(person.phone) { warning("Enter a callable phone number (3 to 15 digits).") }
        if isWorker {
            TextField("Assigned work", text: $person.work, axis: .vertical).lineLimit(2...)
            if !person.name.isBlank && person.work.isBlank { warning("Describe this contractor's assignment.") }
        }
    }

    private func warning(_ text: String) -> some View { Text(text).font(.footnote).foregroundStyle(.red) }
}
