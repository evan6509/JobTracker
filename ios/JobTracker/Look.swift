import SwiftUI

/// The app's colours. The first three follow Apple's light and dark modes, and the rest are themes with their own.
enum Look: String, CaseIterable, Identifiable {
    case system, light, dark, ocean, sunset, lavender, midnight, ember

    var id: String { rawValue }
    var label: String { self == .system ? "Automatic" : rawValue.capitalized }

    var scheme: ColorScheme? {
        switch self {
        case .system: nil
        case .light, .ocean, .sunset, .lavender: .light
        case .dark, .midnight, .ember: .dark
        }
    }

    /// For text and icons. Apple's own green is too pale to read on glass in light mode.
    var accent: Color {
        switch self {
        case .system, .light, .dark: Color(UIColor { $0.userInterfaceStyle == .dark ? .systemGreen : UIColor(red: 0, green: 0.4, blue: 0.2, alpha: 1) })
        case .ocean: Color(hex: 0x00557F)
        case .sunset: Color(hex: 0x9C2F12)
        case .lavender: Color(hex: 0x4A2890)
        case .midnight: Color(hex: 0xA9B4FF)
        case .ember: Color(hex: 0xFFB066)
        }
    }

    /// Dark enough for white text on top.
    var fill: Color {
        switch self {
        case .system, .light, .dark: Color(hex: 0x007338)
        case .ocean: Color(hex: 0x00648F)
        case .sunset: Color(hex: 0xB03A17)
        case .lavender: Color(hex: 0x6A42BC)
        case .midnight: Color(hex: 0x4A55C8)
        case .ember: Color(hex: 0xAD4512)
        }
    }

    /// Top, middle and bottom of the backdrop, then its glow.
    var backdrop: [Color] {
        switch self {
        case .system, .light, .dark: [.green, .teal, .blue, .mint]
        case .ocean: [.cyan, .blue, .teal, .cyan]
        case .sunset: [.orange, .pink, .purple, .yellow]
        case .lavender: [.purple, .pink, .indigo, .purple]
        case .midnight: [.indigo, .blue, .purple, .indigo]
        case .ember: [.red, .orange, .brown, .orange]
        }
    }
}

private extension Color {
    init(hex: Int) { self.init(red: Double(hex >> 16) / 255, green: Double(hex >> 8 & 255) / 255, blue: Double(hex & 255) / 255) }
}

struct LookPicker: View {
    @AppStorage("appearance") private var look = Look.system

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 72))], spacing: 14) {
            ForEach(Look.allCases) { option in
                Button { look = option } label: {
                    VStack(spacing: 6) {
                        swatch(option).frame(width: 48, height: 48).clipShape(Circle())
                            .overlay { Circle().stroke(.secondary.opacity(0.4)) }
                            .padding(4).overlay { if look == option { Circle().stroke(.tint, lineWidth: 3) } }
                        Text(option.label).font(.caption).fontWeight(look == option ? .bold : .regular).lineLimit(1).minimumScaleFactor(0.8)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain).accessibilityAddTraits(look == option ? .isSelected : [])
            }
        }
        .padding(.vertical, 6)
    }

    @ViewBuilder private func swatch(_ option: Look) -> some View {
        if option == .system {
            HStack(spacing: 0) {
                Backdrop(look: .light).environment(\.colorScheme, .light)
                Backdrop(look: .dark).environment(\.colorScheme, .dark)
            }
        } else { Backdrop(look: option).environment(\.colorScheme, option.scheme ?? .light) }
    }
}

struct Backdrop: View {
    let look: Look

    var body: some View {
        GeometryReader { area in
            let colors = look.backdrop, size = max(area.size.width, area.size.height)
            ZStack {
                Color(.systemGroupedBackground)
                LinearGradient(colors: [colors[0].opacity(0.28), colors[1].opacity(0.16), colors[2].opacity(0.22)], startPoint: .topLeading, endPoint: .bottomTrailing)
                RadialGradient(colors: [colors[3].opacity(0.3), .clear], center: .init(x: 0.9, y: 0.2), startRadius: 0, endRadius: size * 0.36)
                RadialGradient(colors: [colors[0].opacity(0.22), .clear], center: .init(x: 0.1, y: 0.8), startRadius: 0, endRadius: size * 0.38)
            }
        }
    }
}
