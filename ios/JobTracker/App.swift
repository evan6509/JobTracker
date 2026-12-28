import SwiftUI

@main
struct JobTrackerApp: App {
    @StateObject private var server = Server()
    @StateObject private var store = Store()
    @StateObject private var link = CompanyLink()

    var body: some Scene {
        WindowGroup { RootView().environmentObject(server).environmentObject(store).environmentObject(link) }
    }
}

struct RootView: View {
    @EnvironmentObject private var server: Server
    @EnvironmentObject private var store: Store
    @EnvironmentObject private var link: CompanyLink
    @Environment(\.scenePhase) private var phase
    @AppStorage("appearance") private var look = Look.system

    var body: some View {
        Group {
            if store.unreadable {
                ContentUnavailableView {
                    Label("Your jobs can't be opened", systemImage: "exclamationmark.triangle")
                } description: { Text("They're still saved on this iPhone, and nothing has been changed.") } actions: {
                    Button("Try again") { store.load() }
                }
            } else { tabs }
        }
        .tint(look.accent)
        .preferredColorScheme(look.scheme)
        .fullScreenCover(item: $store.editor) { EditorView(target: $0).environmentObject(store).environmentObject(server) }
        .alert("Make this the active job?", isPresented: present($store.activating), presenting: store.activating) { id in
            Button("Activate") { store.change { $0.setState(id, .active) } }
            Button(active(besides: id) == nil ? "Keep planned" : "Cancel", role: .cancel) {}
        } message: { id in
            Text(active(besides: id).map { "\($0.label) will move back to Planning. Only one job can be active." } ?? "You can keep it planned and activate it later.")
        }
        .messageAlert(store, when: store.editor == nil && !store.sheetOpen)
        .task(id: phase == .active && store.data.company != nil) {
            guard phase == .active, store.data.company != nil else { return }
            await link.refresh(store, now: true)
            // A little randomness keeps a whole crew's phones from asking at the same moment.
            while (try? await Task.sleep(for: .seconds(60 + Double.random(in: 0...5)))) != nil { await link.refresh(store) }
        }
        .task(id: Edits(count: store.edits, editing: store.editingCompanyJob)) {
            guard store.data.company != nil, (try? await Task.sleep(for: .seconds(1))) != nil, !store.data.companyChanges().isEmpty else { return }
            // Not cancelled by the next edit, which would lose the server's answer.
            Task { await link.refresh(store) }
        }
        .onChange(of: phase, initial: true) { _, now in
            guard now == .active, server.password != nil else { return }
            Task {
                await server.refreshRequests()
                await store.closePages(server)
            }
        }
    }

    private struct Edits: Equatable { let count: Int; let editing: Bool }

    private func active(besides id: String) -> Job? { store.data.jobs.first { $0.state == .active && $0.id != id && !store.data.isCompany($0.id) && !store.data.isCompany(id) } }

    private var tabs: some View {
        TabView(selection: $store.tab) {
            JobsView().tabItem { Label("Jobs", systemImage: "hammer") }.tag(Store.Tab.jobs)
            ToolsView().tabItem { Label("Tools", systemImage: "wrench.and.screwdriver") }.tag(Store.Tab.tools)
            RequestsView().tabItem { Label("Requests", systemImage: "tray") }.badge(server.requests?.count ?? 0).tag(Store.Tab.requests)
            HistoryView().tabItem { Label("History", systemImage: "clock") }.tag(Store.Tab.history)
            SettingsView().tabItem { Label("Settings", systemImage: "gear") }.tag(Store.Tab.settings)
        }
        .toolMoves()
    }
}

func present<T>(_ item: Binding<T?>) -> Binding<Bool> {
    Binding { item.wrappedValue != nil } set: { if !$0 { item.wrappedValue = nil } }
}

extension View {
    func messageAlert(_ store: Store, when active: Bool = true) -> some View {
        alert("JobTracker", isPresented: Binding { active && store.message != nil } set: { if !$0 { store.message = nil } }) {
            Button("OK", role: .cancel) {}
        } message: { Text(store.message ?? "") }
    }

    /// Shows messages on top of a sheet, where the main screen's alert can't.
    func sheetMessages(_ store: Store) -> some View {
        messageAlert(store).onAppear { store.sheetOpen = true }.onDisappear { store.sheetOpen = false }
    }

    func errorAlert(_ message: Binding<String?>) -> some View {
        alert("Something went wrong", isPresented: present(message)) { Button("OK", role: .cancel) {} } message: { Text(message.wrappedValue ?? "") }
    }
}

/// The text to show for an error, or nil when the screen just went away.
func shown(_ error: Error) -> String? {
    if error is CancellationError || (error as? URLError)?.code == .cancelled { return nil }
    return error.localizedDescription
}

/// Escapes everything that could add its own fields to a mail, phone or map link.
func escaped(_ text: String) -> String {
    text.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "@.-_"))) ?? ""
}

struct NavigateLink: View {
    let address: String
    var body: some View {
        if let url = URL(string: "https://maps.apple.com/?daddr=\(escaped(address))") {
            Link(destination: url) { Label("Navigate", systemImage: "location.fill") }
        }
    }
}

struct CallLink: View {
    let phone: String
    var body: some View {
        if let url = URL(string: "tel:\(Rules.dialable(phone))") {
            Link(destination: url) { Label("Call \(Phone.display(phone))", systemImage: "phone") }
        }
    }
}
