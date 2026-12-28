import SwiftUI

struct SettingsView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var server: Server
    @AppStorage("companyName") private var company = ""
    @AppStorage("shareQR") private var shareQR = true
    @AppStorage("sharePDF") private var sharePDF = true
    @AppStorage("skipConfirm") private var skipConfirm = false
    @State private var clearing = false

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section {
                        TextField("Company name", text: $company)
                    } header: { Text("Company") } footer: { Text("Shown on exported PDFs.") }
                    WebsiteSection()
                    CompanySection()
                    Section("Appearance") {
                        LookPicker()
                    }
                    Section {
                        Toggle("QR code", isOn: $shareQR).disabled(shareQR && !sharePDF)
                        Toggle("PDF", isOn: $sharePDF).disabled(sharePDF && !shareQR)
                    } header: { Text("Share job") } footer: { Text("Keep at least one sharing option on.") }
                    Section {
                        Toggle("Skip confirmation for long swipes", isOn: $skipConfirm)
                    } header: { Text("Swipe to delete") } footer: { Text("Swipe a job or draft all the way left to move it straight to Recently Deleted.") }
                    Section {
                        NavigationLink { RecentlyDeletedView() } label: { LabeledContent("Recently Deleted", value: "\(store.data.recycled.count)") }
                        Button("Clear all data", role: .destructive) { clearing = true }
                    }
                    Section("About") { LabeledContent("App version", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "") }
                }
                .glassRows()
            }
            .backdrop()
            .navigationTitle("Settings")
            .alert("Clear all JobTracker data?", isPresented: $clearing) {
                Button("Clear all data", role: .destructive) {
                    server.signOut()
                    store.clearAll()
                }
            } message: {
                Text("This erases all jobs, drafts, deleted jobs, photos, videos, prices, tools, settings and the saved password on this iPhone, and can't be undone. Client pages stay online, so turn off their links first if you don't want them." + (store.data.company == nil ? "" : " Company jobs stay on the other phones. Leave the company first, so this phone isn't left on the list."))
            }
        }
    }
}

private struct WebsiteSection: View {
    @EnvironmentObject private var server: Server
    @State private var typed = ""
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        Section {
            if server.password == nil {
                SecureField("Server password", text: $typed).textContentType(.password)
                Button(busy ? "Checking…" : "Sign in") { signIn() }.disabled(busy || typed.isBlank)
            } else {
                Label("Signed in", systemImage: "checkmark.circle.fill")
                NavigationLink("Other client pages") { PagesView() }
                Button("Sign out") { server.signOut() }
            }
        } header: { Text("Website") } footer: {
            if server.password == nil, let message = error ?? server.signInMessage { Text(message).foregroundStyle(.red) } else {
                Text("Optional. Shows estimate requests and sends progress updates to your clients' pages.")
            }
        }
    }

    private func signIn() {
        busy = true
        error = nil
        Task {
            do {
                try await server.signIn(typed.trimmingCharacters(in: .whitespacesAndNewlines))
                typed = ""
            } catch { self.error = error.localizedDescription }
            busy = false
        }
    }
}

private struct RecentlyDeletedView: View {
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var server: Server
    @State private var deleting: RecycledJob?
    @State private var emptying = false

    var body: some View {
        List {
            Group {
                if !entries.isEmpty {
                    Section {
                        ForEach(entries) { entry in
                            VStack(alignment: .leading, spacing: 4) {
                                Text(entry.job.label).font(.headline)
                                Text("\(entry.draft ? "Draft" : "Job") · Deleted \(Date(timeIntervalSince1970: Double(entry.deletedAt) / 1000).formatted(date: .abbreviated, time: .shortened))").foregroundStyle(.secondary)
                                if !entry.job.address.isBlank { Text(entry.job.address).foregroundStyle(.secondary) }
                                HStack {
                                    Button("Restore") { store.restore(entry.id) }
                                    Button("Delete forever", role: .destructive) { deleting = entry }.tint(.red)
                                }
                                .glassButton().padding(.top, 4)
                            }
                            .font(.subheadline)
                        }
                    } footer: { Text("Deleted jobs and drafts stay here until you restore them or delete them forever. Active jobs return to Planning.") }
                }
            }
            .glassRows()
        }
        .backdrop()
        .overlay { if entries.isEmpty { ContentUnavailableView("Nothing here", systemImage: "trash", description: Text("Deleted jobs and drafts stay here until you restore them or delete them forever.")) } }
        .navigationTitle("Recently Deleted")
        .toolbar { if !entries.isEmpty { Button("Delete all", role: .destructive) { emptying = true } } }
        .alert("Delete \(deleting?.job.label ?? "this") forever?", isPresented: present($deleting), presenting: deleting) { entry in
            Button("Delete forever", role: .destructive) { store.deleteForever([entry.id], server: server) }
        } message: { _ in Text("This removes it for good, with its materials, prices, photos, videos and client updates, and turns off its client link. You can't undo this.") }
        .alert("Delete everything here?", isPresented: $emptying) {
            Button("Delete all", role: .destructive) { store.deleteForever(Set(entries.map(\.id)), server: server) }
        } message: { Text("This permanently deletes every job and draft in Recently Deleted. You can't undo this.") }
    }

    private var entries: [RecycledJob] { store.data.recycled.sorted { $0.deletedAt > $1.deletedAt } }
}
