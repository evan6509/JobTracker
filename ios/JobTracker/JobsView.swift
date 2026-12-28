import SwiftUI

struct JobsView: View {
    @EnvironmentObject private var store: Store
    @AppStorage("skipConfirm") private var skipConfirm = false
    @State private var deleting: Job?
    @State private var scanning = false

    var body: some View {
        NavigationStack(path: $store.path) {
            List {
                Group {
                    if !store.data.jobsToSettle.isEmpty {
                        Section("Changed on two phones") { ForEach(store.data.jobsToSettle) { job in NavigationLink("Choose what to keep: \(job.label)") { SettleView(id: job.id) } } }
                    }
                    if !store.data.drafts.isEmpty {
                        Section("Drafts (\(store.data.drafts.count) of \(AppData.maxDrafts))") {
                            ForEach(store.data.drafts) { draft in
                                Button { store.editor = EditorTarget(id: draft.id, section: store.data.draftSteps[draft.id] ?? 0) } label: {
                                    VStack(alignment: .leading) {
                                        Text(draft.label).foregroundStyle(Color.primary)
                                        Text("Continue setup").font(.subheadline).foregroundStyle(Color.secondary)
                                    }
                                }
                                .swipeActions(allowsFullSwipe: skipConfirm) { deleteActions(draft) }
                            }
                        }
                    }
                    if !jobs.isEmpty {
                        Section {
                            ForEach(jobs) { job in
                                NavigationLink(value: job.id) { JobRow(job: job) }
                                    .swipeActions(edge: .leading) {
                                        if job.id != jobs.first?.id {
                                            Button("Move to top", systemImage: "arrow.up.to.line") {
                                                withAnimation { store.change { $0.reorder([job.id] + jobs.map(\.id).filter { $0 != job.id }) } }
                                            }.tint(.blue)
                                        }
                                    }
                                    .swipeActions(allowsFullSwipe: skipConfirm && !store.data.isCompany(job.id)) { if store.data.canDelete(job.id) { deleteActions(job) } }
                            }
                            .onMove { from, to in
                                var ids = jobs.map(\.id)
                                ids.move(fromOffsets: from, toOffset: to)
                                store.change { $0.reorder(ids) }
                            }
                        } header: { Text("\(jobs.count) \(jobs.count == 1 ? "job" : "jobs") in progress") } footer: {
                            if jobs.count > 1 { Text("Touch and hold a job to reorder. Swipe right to move it to the top, or left to delete it.") }
                        }
                    }
                }
                .glassRows()
            }
            .backdrop()
            .overlay {
                if jobs.isEmpty && store.data.drafts.isEmpty {
                    ContentUnavailableView {
                        Label("No jobs in progress", systemImage: "hammer")
                    } description: { Text("Create a job, or scan one from another phone.") } actions: {
                        Button("New job") { store.newDraft() }.mainButton()
                    }
                }
            }
            .navigationTitle("Your jobs")
            .navigationDestination(for: String.self) { DetailView(id: $0) }
            .toolbar {
                Button("Scan job QR code", systemImage: "qrcode.viewfinder") { scanning = true }
                Button("New job", systemImage: "plus") { store.newDraft() }
            }
            .sheet(isPresented: $scanning) { ScanView() }
            .alert("Delete \(deleting?.label ?? "job")?", isPresented: present($deleting), presenting: deleting) { job in
                Button("Delete", role: .destructive) { store.change { $0.recycle(job.id) } }
            } message: { job in Text(shared(job.id) ? "This deletes it on every company phone. You can restore it from Company phones in Settings." + store.data.toolsLeft(at: job.id) : "It moves to Recently Deleted in Settings with its materials, prices, photos and videos. You can restore it later." + store.data.toolsLeft(at: job.id)) }
        }
    }

    private var jobs: [Job] { store.data.open }
    private func shared(_ id: String) -> Bool { store.data.company?.jobs[id]?.saved.isEmpty == false }

    @ViewBuilder private func deleteActions(_ job: Job) -> some View {
        if skipConfirm && !store.data.isCompany(job.id) {
            Button("Delete now", systemImage: "trash", role: .destructive) { store.change { $0.recycle(job.id) } }
            Button("Delete…", systemImage: "questionmark") { deleting = job }.tint(.orange)
        } else {
            Button("Delete", systemImage: "trash") { deleting = job }.tint(.red)
        }
    }
}

struct JobRow: View {
    @EnvironmentObject private var store: Store
    let job: Job

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if store.data.shows(job.id, .status) { StateBadge(state: job.state) }
            Text(job.label).font(.headline).foregroundStyle(Color.primary).lineLimit(2)
            if !job.address.isBlank { Label(job.address, systemImage: "mappin.and.ellipse").lineLimit(2) }
            if !job.startDate.isBlank { Label(job.scheduleSummary, systemImage: "calendar").lineLimit(2) }
            if job.address.isBlank && job.startDate.isBlank { Text("Add a site or date to get started") }
            CompanyBadge(id: job.id)
            if !job.address.isBlank { NavigateLink(address: job.address).glassButton().controlSize(.small).foregroundStyle(.tint).padding(.top, 4) }
        }
        .font(.subheadline)
        .foregroundStyle(.secondary)
        .padding(.vertical, 4)
    }
}

struct StateBadge: View {
    @AppStorage("appearance") private var look = Look.system
    let state: Job.State

    var body: some View {
        Text(state == .planned ? "Planning" : state.rawValue)
            .font(.caption.weight(.semibold))
            .padding(.horizontal, 8).padding(.vertical, 3)
            .foregroundStyle(color)
            .background(color.opacity(0.15), in: Capsule())
    }

    private var color: Color { state == .active ? look.accent : state == .planned ? .planning : .secondary }
}

struct HistoryView: View {
    @EnvironmentObject private var store: Store

    var body: some View {
        NavigationStack {
            List(store.data.completed) { job in NavigationLink(value: job.id) { JobRow(job: job) }.glassRows() }
                .backdrop()
                .overlay {
                    if store.data.completed.isEmpty {
                        ContentUnavailableView("No completed jobs yet", systemImage: "clock", description: Text("Completed jobs stay here for reference."))
                    }
                }
                .navigationTitle("History")
                .navigationDestination(for: String.self) { DetailView(id: $0) }
        }
    }
}
