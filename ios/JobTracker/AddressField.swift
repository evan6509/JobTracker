import CoreLocation
import MapKit
import SwiftUI

struct AddressField: View {
    @Binding var address: String
    let isShown: Bool
    @StateObject private var search = AddressSearch()
    @FocusState private var focused: Bool

    var body: some View {
        TextField("Street address", text: $address, axis: .vertical)
            .textContentType(.fullStreetAddress)
            .focused($focused)
            .onChange(of: address) { _, typed in if focused { search.look(for: typed) } }
            .onChange(of: focused) { _, now in if now { search.askForLocation() } }
        if focused {
            ForEach(search.results, id: \.self) { result in
                Button {
                    focused = false
                    Task { address = await search.address(of: result) }
                } label: {
                    VStack(alignment: .leading) {
                        Text(result.title).foregroundStyle(Color.primary)
                        Text(result.subtitle).font(.subheadline).foregroundStyle(Color.secondary)
                    }
                }
            }
            if search.failed { Text("No suggestions found. You can use the address you typed.").font(.footnote).foregroundStyle(.secondary) }
        }
        if !address.isBlank && !focused { NavigateLink(address: address) }
    }
}

/// Apple Maps address suggestions, favoring places near the phone when it's allowed to know where it is.
@MainActor
private final class AddressSearch: NSObject, ObservableObject, MKLocalSearchCompleterDelegate, CLLocationManagerDelegate {
    @Published private(set) var results: [MKLocalSearchCompletion] = []
    @Published private(set) var failed = false
    private let completer = MKLocalSearchCompleter()
    private let location = CLLocationManager()

    override init() {
        super.init()
        completer.resultTypes = .address
        completer.delegate = self
        location.desiredAccuracy = kCLLocationAccuracyKilometer
        location.delegate = self
    }

    func look(for typed: String) {
        failed = false
        if typed.trimmingCharacters(in: .whitespacesAndNewlines).count < 3 { results = [] } else { completer.queryFragment = String(typed.prefix(200)) }
    }

    func askForLocation() {
        if location.authorizationStatus == .notDetermined { location.requestWhenInUseAuthorization() }
    }

    /// The full postal address. The street line stays as suggested, so a house number is never lost.
    func address(of result: MKLocalSearchCompletion) async -> String {
        results = []
        let plain = [result.title, result.subtitle].filter { !$0.isEmpty }.joined(separator: ", ")
        guard let place = try? await MKLocalSearch(request: .init(completion: result)).start().mapItems.first?.placemark, let city = place.locality else { return plain }
        let region = [place.administrativeArea, place.postalCode].compactMap { $0 }.joined(separator: " ")
        return [result.title, city, region].filter { !$0.isEmpty }.joined(separator: ", ")
    }

    nonisolated func completerDidUpdateResults(_ completer: MKLocalSearchCompleter) {
        MainActor.assumeIsolated {
            results = Array(completer.results.prefix(5))
            failed = results.isEmpty
        }
    }
    nonisolated func completer(_ completer: MKLocalSearchCompleter, didFailWithError error: Error) {
        MainActor.assumeIsolated { (results, failed) = ([], true) }
    }
    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        if [.authorizedWhenInUse, .authorizedAlways].contains(manager.authorizationStatus) { manager.requestLocation() }
    }
    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let here = locations.last else { return }
        MainActor.assumeIsolated {
            completer.region = MKCoordinateRegion(center: here.coordinate, latitudinalMeters: 80_000, longitudinalMeters: 80_000)
        }
    }
    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}
}
