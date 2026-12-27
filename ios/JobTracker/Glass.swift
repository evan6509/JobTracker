import SwiftUI

extension Color {
    static let planning = Color(UIColor { $0.userInterfaceStyle == .dark ? .systemOrange : UIColor(red: 0.6, green: 0.27, blue: 0, alpha: 1) })
}

// Apple's glass needs iOS 26. Older versions get the closest standard look.
extension View {
    /// Clear glass lets the most show through, so it's for short, bold labels. Other text uses regular glass.
    @ViewBuilder func glass(_ tint: Color? = nil, clear: Bool = false, interactive: Bool = false, in shape: some Shape) -> some View {
        if #available(iOS 26, *) { glassEffect((clear ? Glass.clear : .regular).tint(tint).interactive(interactive), in: shape) } else {
            background(tint.map { AnyShapeStyle($0) } ?? AnyShapeStyle(.regularMaterial), in: shape)
        }
    }

    @ViewBuilder func glassButton() -> some View {
        if #available(iOS 26, *) { buttonStyle(.glass(.clear)) } else { buttonStyle(.bordered).buttonBorderShape(.capsule) }
    }

    func mainButton() -> some View { modifier(MainButton()) }

    /// See-through rows, for screens on the coloured backdrop.
    func glassRows() -> some View { listRowBackground(Color(.secondarySystemGroupedBackground).opacity(0.65)) }

    /// Glass needs some colour behind it to show.
    func backdrop() -> some View { scrollContentBackground(.hidden).background { ThemedBackdrop().ignoresSafeArea() } }
}

private struct ThemedBackdrop: View {
    @AppStorage("appearance") private var look = Look.system
    var body: some View { Backdrop(look: look) }
}

private struct MainButton: ViewModifier {
    @AppStorage("appearance") private var look = Look.system

    func body(content: Content) -> some View {
        if #available(iOS 26, *) { content.buttonStyle(.glassProminent).tint(look.fill) } else { content.buttonStyle(.borderedProminent).tint(look.fill) }
    }
}
