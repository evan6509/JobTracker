import SwiftUI

struct RequestsView: View {
    @EnvironmentObject private var server: Server
    @EnvironmentObject private var store: Store
    @State private var error: String?
    @State private var deleting: Estimate?

    var body: some View {
        NavigationStack {
            List(server.requests ?? []) { estimate in
                Section { card(estimate) }.glassRows()
            }
            .backdrop()
            .overlay {
                if server.password == nil {
                    ContentUnavailableView {
                        Label("Estimate requests", systemImage: "tray")
                    } description: { Text("Sign in to your website to see the requests sent from it.") } actions: {
                        Button("Open Settings") { store.tab = .settings }.mainButton()
                    }
                } else if let problem = server.requestsProblem, server.requests == nil {
                    ContentUnavailableView("Requests can't be loaded", systemImage: "wifi.exclamationmark", description: Text(problem))
                } else if server.requests == nil { ProgressView() } else if server.requests?.isEmpty == true {
                    ContentUnavailableView("No requests yet", systemImage: "tray")
                }
            }
            .navigationTitle("Requests")
            .refreshable {
                await server.refreshRequests()
                error = server.requestsProblem
            }
            .task { await server.refreshRequests() }
            .errorAlert($error)
            .confirmationDialog("Delete this request?", isPresented: present($deleting),
                                titleVisibility: .visible, presenting: deleting) { estimate in
                Button("Delete", role: .destructive) { delete(estimate) }
            } message: { Text("This removes \($0.name)'s request from the server for every phone and can't be undone. Jobs you made from it stay.") }
        }
    }

    @ViewBuilder private func card(_ estimate: Estimate) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(estimate.project).font(.headline)
            Text(estimate.name)
            Text(estimate.date, format: .relative(presentation: .named)).font(.subheadline).foregroundStyle(.secondary)
            if let timing = estimate.timing, !timing.isEmpty { Text("Timing: \(timing)").font(.subheadline) }
            if !estimate.details.isEmpty { Text(estimate.details).textSelection(.enabled) }
        }
        let phone = Rules.dialable(estimate.phone)
        if !phone.isEmpty {
            link("Call \(estimate.phone)", "phone", "tel:\(phone)")
            link("Text", "message", "sms:\(phone)")
        }
        if let email = estimate.email, !email.isEmpty { link(email, "envelope", "mailto:\(escaped(email))") }
        if !estimate.address.isEmpty { link(estimate.address, "map", "https://maps.apple.com/?daddr=\(escaped(estimate.address))") }
        Button("Make a job", systemImage: "hammer") { store.newDraft(estimate.draft) }
        Button("Delete", systemImage: "trash", role: .destructive) { deleting = estimate }
    }

    @ViewBuilder private func link(_ label: String, _ icon: String, _ address: String) -> some View {
        if let url = URL(string: address) { Link(destination: url) { Label(label, systemImage: icon) } }
    }

    private func delete(_ estimate: Estimate) {
        Task {
            do { try await server.deleteEstimate(estimate.id) } catch { self.error = shown(error) }
        }
    }
}
