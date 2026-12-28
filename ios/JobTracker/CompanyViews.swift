import SwiftUI

struct CompanySection: View {
    @EnvironmentObject private var store: Store

    var body: some View {
        Section {
            NavigationLink { CompanyView() } label: { LabeledContent("Company phones", value: store.data.company.map { $0.lost ? "Link again" : $0.isBoss ? "Boss phone" : $0.canEdit ? "Linked" : "View only" } ?? "Not linked") }
        } footer: { Text("Share jobs between your company's phones. A boss phone picks what each phone can see.") }
    }
}

struct CompanyView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var link: CompanyLink
    @State private var sharing: Set<String>?
    @State private var leaving = false
    @State private var error: String?

    var body: some View {
        Form {
            Group {
                if let company = store.data.company, !company.lost { linked(company) } else { JoinSections { sharing = $0 } }
                if !store.data.notSent.isEmpty {
                    Section { NavigationLink { NotSentView() } label: { LabeledContent("Changes not sent", value: "\(store.data.notSent.count)") } }
                }
            }
            .glassRows()
        }
        .backdrop()
        .navigationTitle("Company phones")
        .navigationBarTitleDisplayMode(.inline)
        .errorAlert($error)
        .sheet(isPresented: present($sharing)) { ShareJobsView(ticked: sharing ?? []) }
        .alert("Leave company?", isPresented: $leaving) {
            Button("Leave company", role: .destructive) { Task { do { try await link.leave(store) } catch { self.error = shown(error) } } }
        } message: {
            Text(store.data.company?.isBoss == true ? "Company jobs stay on this phone as private copies, and stop updating." : "Company jobs will be removed from this phone. Your own jobs stay.")
        }
    }

    @ViewBuilder private func linked(_ company: Company) -> some View {
        Section {
            LabeledContent("This phone", value: company.isBoss ? "Boss phone" : company.canEdit ? "Can edit" : "View only")
            LabeledContent("Last refreshed", value: company.refreshedAt.map { Date(timeIntervalSince1970: Double($0) / 1000).formatted(date: .omitted, time: .shortened) } ?? "Not yet")
            let waiting = store.data.jobs.filter { store.data.isWaiting($0.id) }.count
            if waiting > 0 { LabeledContent("Waiting to send", value: waiting == 1 ? "1 job" : "\(waiting) jobs") }
            Button(link.busy ? "Refreshing…" : "Refresh now") { Task { await link.refresh(store, now: true) } }.disabled(link.busy)
        } footer: { Text(link.problem ?? "Refreshes every minute while the app is open.").foregroundStyle(link.problem == nil ? Color.secondary : Color.red) }
        if !store.data.jobsToSettle.isEmpty {
            Section("Changed on two phones") { ForEach(store.data.jobsToSettle) { job in NavigationLink(job.label) { SettleView(id: job.id) } } }
        }
        if company.isBoss { PhonesSection() }
        Section {
            if company.canEdit { Button("Choose jobs to share") { sharing = [] } }
            if company.isBoss { NavigationLink("Deleted company jobs") { CompanyBinView() } }
            Button("Leave company", role: .destructive) { leaving = true }
        } footer: { Text("Drafts, tools and client pages are never shared. Videos stay only on the phone that added them.") }
    }
}

private struct JoinSections: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var server: Server
    @EnvironmentObject private var link: CompanyLink
    /// Called with the jobs to tick first.
    let joined: (Set<String>) -> Void
    @State private var name = UIDevice.current.name
    @State private var code = ""
    @State private var scanning = false
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        if store.data.company?.lost == true {
            Section { Label("Link this phone again", systemImage: "exclamationmark.triangle").foregroundStyle(.red) } footer: { Text("The company's server doesn't know this phone anymore. Your jobs and unsent changes are still here.") }
        }
        Section {
            TextField("Code", text: $code).textInputAutocapitalization(.characters).autocorrectionDisabled()
            Button("Join") { join(Local.server, JoinCode.clean(code)) }.disabled(busy || JoinCode.clean(code).count != 10)
            Button("Scan QR code", systemImage: "qrcode.viewfinder") { scanning = true }.disabled(busy)
        } header: { Text("Join with a code") } footer: { if let error { Text(error).foregroundStyle(.red) } else { Text("Ask your boss to tap Add a phone. The code works once and lasts 10 minutes.") } }
        .sheet(isPresented: $scanning) { JoinScanner { join($0, $1) } }
        Section {
            if server.password == nil {
                Text("First sign in under Website in Settings with the server password.").foregroundStyle(.secondary)
            } else {
                TextField("Name for this phone", text: $name)
                Button(busy ? "Linking…" : "Set up as boss phone") {
                    run {
                        try await link.setUpBoss(name: name.trimmingCharacters(in: .whitespaces), password: server.password ?? "", store: store)
                        joined(Set(store.data.jobs.map(\.id).filter { !store.data.isCompany($0) }))
                    }
                }
                .disabled(busy || name.isBlank)
            }
        } header: { Text("Set up as boss phone") } footer: { Text("A boss phone sees every company job and picks what other phones see. Nothing is shared until you choose jobs.") }
    }

    private func join(_ server: String, _ code: String) {
        run {
            try await link.join(server: server, code: code, store: store)
            joined([])
        }
    }
    private func run(_ work: @escaping () async throws -> Void) {
        busy = true
        error = nil
        Task {
            do { try await work() } catch { self.error = shown(error) }
            busy = false
        }
    }
}

private struct JoinScanner: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    let found: (String, String) -> Void
    @State private var ready = false
    @State private var wrong = false

    var body: some View {
        NavigationStack {
            Group {
                if ready {
                    Scanner { text in
                        guard let link = JoinCode.read(text, home: Local.server) else { return wrong = true }
                        dismiss()
                        found(link.server, link.code)
                    }
                    .ignoresSafeArea(edges: .bottom)
                    .overlay(alignment: .bottom) { Text(wrong ? "This isn't a company code." : "Point the camera at the code on the boss phone.").padding().glass(in: Capsule()).padding() }
                } else { ContentUnavailableView("The camera isn't available", systemImage: "qrcode.viewfinder", description: Text("Type the code instead.")) }
            }
            .navigationTitle("Join with a code").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .sheetMessages(store)
        .task { ready = await cameraAllowed(store) && Scanner.isSupported }
    }
}

private struct ShareJobsView: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    @State var ticked: Set<String>

    var body: some View {
        let jobs = store.data.jobs.filter { !store.data.isCompany($0.id) }.sorted { ($0.state == .completed ? 1 : 0, $0.priority) < ($1.state == .completed ? 1 : 0, $1.priority) }
        let hidden = store.data.hiddenText(jobs.filter { ticked.contains($0.id) })
        NavigationStack {
            List {
                Group {
                    if !jobs.isEmpty {
                        Section {
                            ForEach(jobs) { job in
                                Toggle(isOn: Binding { ticked.contains(job.id) } set: { if $0 { ticked.insert(job.id) } else { ticked.remove(job.id) } }) {
                                    Text(job.label)
                                    if job.state == .completed { Text("Completed") }
                                }
                            }
                        } footer: { Text("Jobs you leave off stay only on this phone. You can share them later." + (hidden.map { "\n\n" + $0 } ?? "")) }
                    }
                }
                .glassRows()
            }
            .backdrop()
            .overlay { if jobs.isEmpty { ContentUnavailableView("No jobs to share", systemImage: "hammer", description: Text("Every job on this phone is already shared, or there aren't any yet.")) } }
            .navigationTitle("Choose jobs to share").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(jobs.isEmpty ? "Close" : "Not now") { dismiss() } }
                if !jobs.isEmpty {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Share") {
                            store.change { $0.share(ticked) }
                            dismiss()
                        }
                        .disabled(ticked.isEmpty)
                    }
                }
            }
        }
    }
}

extension AppData {
    /// The warning before sharing jobs with details this phone will stop seeing.
    func hiddenText(_ jobs: [Job]) -> String? {
        let hidden = Set(jobs.flatMap(hiddenWhenShared))
        guard !hidden.isEmpty else { return nil }
        let names = SyncField.allCases.filter(hidden.contains).map { $0.title.lowercased() }.formatted(.list(type: .and))
        return "Your boss will get the \(names). They'll be hidden on this phone after you share."
    }
}

// MARK: - Phones

private struct PhonesSection: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var link: CompanyLink
    @State private var phones: [CompanyPhone]?
    @State private var error: String?

    var body: some View {
        Section {
            ForEach(phones ?? []) { phone in
                NavigationLink { PhoneView(phone: phone) } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(phone.name.isBlank ? "Unnamed phone" : phone.name) + Text(phone.id == store.data.company?.phoneId ? " (this phone)" : "").foregroundStyle(.secondary)
                        Text(summary(phone)).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
            NavigationLink { PhoneView(phone: nil) } label: { Label("Add a phone", systemImage: "plus") }
        } header: { Text("Phones") } footer: { if let error { Text(error).foregroundStyle(.red) } }
        .task { await load() }
        .onAppear { Task { await load() } }
    }

    private func load() async { do { phones = try await link.phones(store); error = nil } catch { self.error = shown(error) } }

    private func summary(_ phone: CompanyPhone) -> String {
        let what = phone.role == "boss" ? "Boss phone" : (phone.access.allJobs ? "All jobs" : phone.access.jobs.count == 1 ? "1 job" : "\(phone.access.jobs.count) jobs") + (phone.access.canEdit ? "" : " · View only")
        return what + (phone.lastSeen.map { " · Seen " + Date(timeIntervalSince1970: Double($0) / 1000).formatted(.relative(presentation: .named)) } ?? "")
    }
}

/// Adds a phone, or changes one.
private struct PhoneView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var link: CompanyLink
    @Environment(\.dismiss) private var dismiss
    let phone: CompanyPhone?
    @State private var name: String
    @State private var boss: Bool
    @State private var access: Access
    @State private var code: PhoneCode?
    @State private var busy = false
    @State private var removing = false
    @State private var error: String?

    init(phone: CompanyPhone?) {
        self.phone = phone
        _name = State(initialValue: phone?.name ?? "")
        _boss = State(initialValue: phone?.role == "boss")
        _access = State(initialValue: phone?.access ?? Access())
    }

    var body: some View {
        Form {
            Group { if let code { codeSections(code) } else { settings } }.glassRows()
        }
        .backdrop()
        .navigationTitle(phone == nil ? "Add a phone" : "Phone").navigationBarTitleDisplayMode(.inline)
        .errorAlert($error)
        .alert("Remove \(name)?", isPresented: $removing) {
            Button("Remove phone", role: .destructive) { run { if let phone { try await link.remove(store, phone) }; dismiss() } }
        } message: { Text("Its company jobs are deleted the next time it's online. Its own jobs stay.") }
    }

    @ViewBuilder private var settings: some View {
        Section { TextField("Name, such as Sam's phone", text: $name) } header: { Text("Phone") }
        Section { Toggle("Boss phone", isOn: $boss) } footer: { Text("Boss phones see and change everything, delete jobs, and manage phones.") }
        if !boss {
            Section { Toggle("Can edit", isOn: $access.canEdit) } footer: { Text("Off makes it view only.") }
            Section {
                Toggle("All jobs", isOn: $access.allJobs)
                if !access.allJobs {
                    ForEach(store.data.jobs.filter { store.data.isCompany($0.id) }) { job in
                        Toggle(job.label, isOn: Binding { access.jobs.contains(job.id) } set: { on in access.jobs.removeAll { $0 == job.id }; if on { access.jobs.append(job.id) } })
                    }
                }
            } header: { Text("Jobs it can see") } footer: { if phone?.access.allJobs == true && !access.allJobs { Text("Also pick the jobs this phone made, or it will lose them.") } }
            Section("Details it can see") {
                ForEach(SyncField.allCases, id: \.self) { field in
                    Toggle(field.title, isOn: Binding { access.groups.contains(field.rawValue) } set: { on in
                        // Prices belong to materials, so they can't be shown alone.
                        access.groups.removeAll { $0 == field.rawValue || (!on && field == .inventory && $0 == SyncField.prices.rawValue) }
                        if on { access.groups.append(field.rawValue) }
                    })
                    .disabled(field == .prices && !access.groups.contains(SyncField.inventory.rawValue))
                }
            }
        }
        Section {
            Button(busy ? "Saving…" : phone == nil ? "Show code" : "Save") {
                run {
                    let role = boss ? "boss" : "crew", title = name.trimmingCharacters(in: .whitespaces)
                    if let phone {
                        try await link.save(store, phone, name: title, role: role, access: access)
                        dismiss()
                    } else { code = try await link.makeCode(store, name: title, role: role, access: access) }
                }
            }
            .disabled(busy || name.isBlank)
            if let phone, phone.id != store.data.company?.phoneId { Button("Remove phone", role: .destructive) { removing = true } }
        }
    }

    @ViewBuilder private func codeSections(_ code: PhoneCode) -> some View {
        Section {
            if let server = store.data.company?.server, let image = qrImage("\(server)/crew#code=\(code.code)") {
                Image(uiImage: image).interpolation(.none).resizable().scaledToFit().padding().background(.white, in: RoundedRectangle(cornerRadius: 12)).accessibilityLabel("QR code to join")
            }
            Text(code.code.prefix(5) + " " + code.code.dropFirst(5)).font(.title.monospaced().bold()).frame(maxWidth: .infinity).textSelection(.enabled)
        } header: { Text("On the other phone, open Company phones and tap Join with a code.").textCase(nil) } footer: {
            Text("Works once, until \(Date(timeIntervalSince1970: Double(code.expiresAt) / 1000).formatted(date: .omitted, time: .shortened)). On an iPhone without the app, scan it with the camera to open the crew page.")
        }
        Section { Button("Done") { dismiss() } }
    }

    private func run(_ work: @escaping () async throws -> Void) {
        busy = true
        Task {
            do { try await work() } catch { self.error = shown(error) }
            busy = false
        }
    }
}

private struct CompanyBinView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var link: CompanyLink
    @EnvironmentObject private var server: Server
    @State private var jobs: [DeletedJob]?
    @State private var purging: DeletedJob?
    @State private var error: String?

    var body: some View {
        List(jobs ?? []) { job in
            VStack(alignment: .leading, spacing: 4) {
                Text(job.name.isBlank ? "Untitled job" : job.name).font(.headline)
                Text("Deleted \(Date(timeIntervalSince1970: Double(job.deletedAt) / 1000).formatted(date: .abbreviated, time: .shortened))").font(.subheadline).foregroundStyle(.secondary)
                HStack {
                    Button("Restore") { act(job, "restore") }
                    Button("Delete forever", role: .destructive) { purging = job }.tint(.red)
                }
                .glassButton().padding(.top, 4)
            }
            .glassRows()
        }
        .backdrop()
        .overlay { if jobs?.isEmpty == true { ContentUnavailableView("Nothing here", systemImage: "trash") } else if jobs == nil && error == nil { ProgressView() } }
        .navigationTitle("Deleted company jobs").navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .errorAlert($error)
        .alert("Delete \(purging?.name ?? "this") forever?", isPresented: present($purging), presenting: purging) { job in
            Button("Delete forever", role: .destructive) { act(job, "purge") }
        } message: { _ in Text("This removes it from every company phone for good, with its photos. You can't undo this.") }
    }

    private func load() async { do { jobs = try await link.bin(store) } catch { self.error = shown(error) } }
    private func act(_ job: DeletedJob, _ op: String) {
        Task {
            do { try await link.settle(store, job.id, op: op) } catch { self.error = shown(error) }
            await store.closePages(server)
            await load()
        }
    }
}

// MARK: - Changes that need a person

/// Shows both versions of each part two phones changed.
struct SettleView: View {
    @EnvironmentObject private var store: Store
    @Environment(\.dismiss) private var dismiss
    let id: String

    var body: some View {
        let fields = store.data.conflicts(id), whole = store.data.company?.jobs[id]?.wholeJob == true
        List {
            Group {
                if whole {
                    Section { Text("The company already has this job, with different details. Pick one copy.") }
                    ForEach(fields, id: \.self) { field in Section(field.title) { both(field) } }
                    Section {
                        Button("Use mine") { choose(fields, mine: true) }
                        Button("Use the company's copy") { choose(fields, mine: false) }
                    }
                } else {
                    ForEach(fields, id: \.self) { field in
                        Section(field.title) {
                            both(field)
                            Button("Keep mine") { choose([field], mine: true) }
                            Button("Keep theirs") { choose([field], mine: false) }
                        }
                    }
                }
            }
            .glassRows()
        }
        .backdrop()
        .navigationTitle(store.data.find(id)?.label ?? "Job").navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder private func both(_ field: SyncField) -> some View {
        if let sides = store.data.sides(field, of: id) {
            side("Mine", sides.mine)
            side("Theirs", sides.theirs)
        }
    }
    private func side(_ title: String, _ text: String) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
            Text(text).textSelection(.enabled)
        }
        .accessibilityElement(children: .combine)
    }
    private func choose(_ fields: [SyncField], mine: Bool) {
        store.companyChange { data in for field in fields { data.choose(mine: mine, field, for: id) } }
        if store.data.conflicts(id).isEmpty { dismiss() }
    }
}

private struct NotSentView: View {
    @EnvironmentObject private var store: Store

    var body: some View {
        List {
            ForEach(store.data.notSent.reversed()) { change in
                Section {
                    Text(change.job).font(.headline)
                    LabeledContent(change.part) { Text(change.text).textSelection(.enabled) }
                    Text(change.reason).foregroundStyle(.secondary)
                    if let copy = change.copy {
                        Button("Keep my copy as a private job") { store.change { $0.keepCopy(copy); $0.notSent.removeAll { $0.id == change.id } } }
                    }
                    Button("Clear", role: .destructive) { store.companyChange { $0.notSent.removeAll { $0.id == change.id } } }
                }
            }
            .glassRows()
        }
        .backdrop()
        .overlay { if store.data.notSent.isEmpty { ContentUnavailableView("Everything was sent", systemImage: "checkmark.circle") } }
        .navigationTitle("Changes not sent").navigationBarTitleDisplayMode(.inline)
    }
}

/// One line under a job: whether it's shared, and whether anything is waiting.
struct CompanyBadge: View {
    @EnvironmentObject private var store: Store
    let id: String

    var body: some View {
        if store.data.company != nil {
            if !store.data.isCompany(id) { Label("Only on this phone", systemImage: "iphone") }
            else if !store.data.conflicts(id).isEmpty { Label("Changed on two phones", systemImage: "exclamationmark.triangle").foregroundStyle(Color.planning) }
            else if store.data.isWaiting(id) { Label("Waiting to send", systemImage: "arrow.up.circle") }
        }
    }
}
