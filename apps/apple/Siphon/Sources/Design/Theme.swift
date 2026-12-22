import SwiftUI
import SiphonCore
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// Colours for the whole app. Every theme is free; people can also pick their own accent.
struct Theme: Equatable, Identifiable {
    var id: String
    var name: String
    var bg: Color
    var surface: Color
    var surface2: Color
    var surface3: Color
    var line: Color
    var text: Color
    var text2: Color
    var text3: Color
    var accent: Color
    var accentLight: Color
    var accentDeep: Color
    var onAccent: Color
    var danger: Color
    var success: Color
    var isLight = false
    /// How round cards and buttons are.
    var radius: CGFloat = 14

    static let forest = Theme(id: "forest", name: "Forest", bg: Color(hex: "#0C1A15")!, surface: Color(hex: "#13261F")!,
                              surface2: Color(hex: "#1C352B")!, surface3: Color(hex: "#244237")!, line: Color(hex: "#2A4A3D")!,
                              text: Color(hex: "#F5F0E1")!, text2: Color(hex: "#B7C3B8")!, text3: Color(hex: "#8FA095")!,
                              accent: Color(hex: "#E2B45C")!, accentLight: Color(hex: "#F3D699")!, accentDeep: Color(hex: "#A87A2C")!,
                              onAccent: Color(hex: "#1D1403")!, danger: Color(hex: "#F08A74")!, success: Color(hex: "#86D6A0")!, radius: 14)
    static let marquee = Theme(id: "marquee", name: "Marquee", bg: Color(hex: "#0F1014")!, surface: Color(hex: "#181A20")!,
                              surface2: Color(hex: "#23262E")!, surface3: Color(hex: "#2C303A")!, line: Color(hex: "#2D313B")!,
                              text: Color(hex: "#F6F4EF")!, text2: Color(hex: "#B4B6BF")!, text3: Color(hex: "#8B8E99")!,
                              accent: Color(hex: "#FF8A4C")!, accentLight: Color(hex: "#FFB88F")!, accentDeep: Color(hex: "#C75A22")!,
                              onAccent: Color(hex: "#1F0D03")!, danger: Color(hex: "#FF7A6B")!, success: Color(hex: "#6FD39B")!, radius: 12)
    static let daylight = Theme(id: "daylight", name: "Daylight", bg: Color(hex: "#FAF7F2")!, surface: Color(hex: "#FFFFFF")!,
                              surface2: Color(hex: "#EFE9DF")!, surface3: Color(hex: "#E6DED1")!, line: Color(hex: "#E4DCCF")!,
                              text: Color(hex: "#1D1A2B")!, text2: Color(hex: "#5B566B")!, text3: Color(hex: "#716C81")!,
                              accent: Color(hex: "#5B3FD6")!, accentLight: Color(hex: "#8A74E8")!, accentDeep: Color(hex: "#432BA8")!,
                              onAccent: Color(hex: "#FFFFFF")!, danger: Color(hex: "#C23B2A")!, success: Color(hex: "#1A7A4C")!, isLight: true, radius: 18)
    static let ink = Theme(id: "ink", name: "Ink", bg: Color(hex: "#0E0F12")!, surface: Color(hex: "#15171B")!,
                           surface2: Color(hex: "#1C1F24")!, surface3: Color(hex: "#252931")!, line: Color(hex: "#2C3038")!,
                           text: Color(hex: "#F3EEE7")!, text2: Color(hex: "#B1ADA7")!, text3: Color(hex: "#8E8A85")!,
                           accent: Color(hex: "#D08A5A")!, accentLight: Color(hex: "#F2C6A2")!, accentDeep: Color(hex: "#8F5430")!,
                           onAccent: Color(hex: "#1C1009")!, danger: Color(hex: "#EC6F5C")!, success: Color(hex: "#8CC79B")!)
    static let harbor = Theme(id: "harbor", name: "Harbor", bg: Color(hex: "#0A121C")!, surface: Color(hex: "#0F1A27")!,
                              surface2: Color(hex: "#152334")!, surface3: Color(hex: "#1C2E43")!, line: Color(hex: "#233750")!,
                              text: Color(hex: "#EAF1F7")!, text2: Color(hex: "#A5B4C3")!, text3: Color(hex: "#8597A9")!,
                              accent: Color(hex: "#5FB3C9")!, accentLight: Color(hex: "#A9E0EC")!, accentDeep: Color(hex: "#2F7487")!,
                              onAccent: Color(hex: "#061218")!, danger: Color(hex: "#EF7A66")!, success: Color(hex: "#8FD0A0")!)
    static let midnight = Theme(id: "midnight", name: "Midnight", bg: .black, surface: Color(hex: "#0B0B0D")!,
                                surface2: Color(hex: "#141417")!, surface3: Color(hex: "#1D1D21")!, line: Color(hex: "#26262B")!,
                                text: Color(hex: "#F2F2F4")!, text2: Color(hex: "#A8A8AE")!, text3: Color(hex: "#86868D")!,
                                accent: Color(hex: "#B49CFF")!, accentLight: Color(hex: "#DCD1FF")!, accentDeep: Color(hex: "#6C55C7")!,
                                onAccent: Color(hex: "#120B24")!, danger: Color(hex: "#FF7A6B")!, success: Color(hex: "#8ED6A0")!)
    static let paper = Theme(id: "paper", name: "Paper", bg: Color(hex: "#F6F1E6")!, surface: Color(hex: "#FFFDF8")!,
                             surface2: Color(hex: "#F0E9DA")!, surface3: Color(hex: "#E7DDC8")!, line: Color(hex: "#DDD2BB")!,
                             text: Color(hex: "#1F2620")!, text2: Color(hex: "#59625A")!, text3: Color(hex: "#6F776F")!,
                             accent: Color(hex: "#9A7430")!, accentLight: Color(hex: "#C9A35B")!, accentDeep: Color(hex: "#6E5120")!,
                             onAccent: Color(hex: "#FFFDF8")!, danger: Color(hex: "#B8442F")!, success: Color(hex: "#3E7D4C")!, isLight: true)

    static let all: [Theme] = [.forest, .marquee, .daylight, .ink, .harbor, .midnight, .paper]
    static func named(_ id: String) -> Theme { all.first { $0.id == id } ?? .forest }

    func withAccent(_ c: Color) -> Theme {
        var t = self
        t.accent = c
        t.accentLight = c.mix(with: .white, by: 0.45)
        t.accentDeep = c.mix(with: .black, by: 0.35)
        t.onAccent = c.luminance > 0.55 ? Color(hex: "#15120A")! : .white
        return t
    }

    /// The icon's own shading, for the drop itself. Buttons and bars are a flat `accent`.
    var brandGradient: LinearGradient {
        LinearGradient(colors: [accentLight, accent, accentDeep], startPoint: UnitPoint(x: 0.2, y: 0), endPoint: UnitPoint(x: 0.8, y: 1))
    }
    var colorScheme: ColorScheme { isLight ? .light : .dark }
}

private struct ThemeKey: EnvironmentKey { static let defaultValue = Theme.forest }

extension EnvironmentValues {
    var theme: Theme {
        get { self[ThemeKey.self] }
        set { self[ThemeKey.self] = newValue }
    }
}

extension Color {
    init?(hex: String) {
        var s = hex.trimmingCharacters(in: .whitespaces)
        if s.hasPrefix("#") { s.removeFirst() }
        guard s.count == 6, let v = UInt32(s, radix: 16) else { return nil }
        self.init(.sRGB, red: Double((v >> 16) & 0xFF) / 255, green: Double((v >> 8) & 0xFF) / 255, blue: Double(v & 0xFF) / 255, opacity: 1)
    }

    var rgb: (Double, Double, Double) {
        #if os(iOS)
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor(self).getRed(&r, green: &g, blue: &b, alpha: &a)
        return (Double(r), Double(g), Double(b))
        #else
        let c = NSColor(self).usingColorSpace(.sRGB) ?? .gray
        return (Double(c.redComponent), Double(c.greenComponent), Double(c.blueComponent))
        #endif
    }

    var hexString: String {
        let (r, g, b) = rgb
        return String(format: "#%02X%02X%02X", Int(max(0, min(1, r)) * 255), Int(max(0, min(1, g)) * 255), Int(max(0, min(1, b)) * 255))
    }

    var luminance: Double {
        let (r, g, b) = rgb
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    func mix(with other: Color, by t: Double) -> Color {
        let (r1, g1, b1) = rgb, (r2, g2, b2) = other.rgb
        return Color(.sRGB, red: r1 + (r2 - r1) * t, green: g1 + (g2 - g1) * t, blue: b1 + (b2 - b1) * t, opacity: 1)
    }
}

/// Siphon's type: Fraunces (soft, a little wonky) for titles and Radio Canada for everything you read. Both are
/// bundled static instances under the SIL Open Font License (see Resources/Fonts) and scale with Dynamic Type.
enum SiphonFont {
    static func display(_ weight: Font.Weight) -> String {
        switch weight {
        case .bold, .heavy, .black: return "SiphonFraunces-Bold"
        case .semibold: return "SiphonFraunces-SemiBold"
        default: return "SiphonFraunces-Medium"
        }
    }

    static func text(_ weight: Font.Weight) -> String {
        switch weight {
        case .bold, .heavy, .black: return "SiphonRadioCanada-Bold"
        case .semibold: return "SiphonRadioCanada-SemiBold"
        case .medium: return "SiphonRadioCanada-Medium"
        default: return "SiphonRadioCanada-Regular"
        }
    }

    /// The platform's own size for each text style, so the app keeps the system's proportions.
    static func size(_ style: Font.TextStyle) -> CGFloat {
        #if os(macOS)
        switch style {
        case .largeTitle: return 26
        case .title: return 22
        case .title2: return 17
        case .title3: return 15
        case .callout: return 12
        case .subheadline: return 11
        case .footnote, .caption, .caption2: return 10
        default: return 13
        }
        #else
        switch style {
        case .largeTitle: return 34
        case .title: return 28
        case .title2: return 22
        case .title3: return 20
        case .callout: return 16
        case .subheadline: return 15
        case .footnote: return 13
        case .caption: return 12
        case .caption2: return 11
        default: return 17
        }
        #endif
    }

    #if os(iOS)
    /// Large navigation titles in Fraunces, inline ones in Radio Canada.
    static func styleNavigationBars() {
        guard let large = UIFont(name: display(.semibold), size: 34), let inline = UIFont(name: text(.semibold), size: 17) else { return }
        let largeFont = UIFontMetrics(forTextStyle: .largeTitle).scaledFont(for: large)
        let inlineFont = UIFontMetrics(forTextStyle: .headline).scaledFont(for: inline)
        // Bars read their titles from these appearances; keep iOS's own backgrounds (clear at the top, blurred when scrolled).
        let standard = UINavigationBarAppearance()
        standard.configureWithDefaultBackground()
        let edge = UINavigationBarAppearance()
        edge.configureWithTransparentBackground()
        for a in [standard, edge] {
            a.largeTitleTextAttributes = [.font: largeFont]
            a.titleTextAttributes = [.font: inlineFont]
        }
        let bar = UINavigationBar.appearance()
        bar.standardAppearance = standard
        bar.compactAppearance = standard
        bar.scrollEdgeAppearance = edge
        bar.largeTitleTextAttributes = [.font: largeFont]
        bar.titleTextAttributes = [.font: inlineFont]
    }
    #endif
}

extension Font {
    /// Titles: Fraunces, soft and slightly wonky, matching the brand's warm, bookish feel.
    static func display(_ size: CGFloat, weight: Font.Weight = .semibold) -> Font {
        .custom(SiphonFont.display(weight), size: size, relativeTo: size >= 28 ? .largeTitle : size >= 20 ? .title2 : .headline)
    }

    /// Everything else: Radio Canada at the system size for the text style, scaling with Dynamic Type.
    static func ui(_ style: Font.TextStyle, weight: Font.Weight? = nil) -> Font {
        let w = weight ?? (style == .headline ? .semibold : .regular)
        return .custom(SiphonFont.text(w), size: SiphonFont.size(style), relativeTo: style)
    }

    /// A fixed size in Radio Canada (for badges and big numbers that shouldn't follow Dynamic Type).
    static func ui(size: CGFloat, weight: Font.Weight = .regular) -> Font {
        .custom(SiphonFont.text(weight), fixedSize: size)
    }
}

extension Theme {
    /// A theme made in the theme editor or shared from another device.
    init(palette p: ThemePalette) {
        func c(_ key: String) -> Color { Color(hex: p.color(key)) ?? .gray }
        self.init(id: "custom", name: p.name, bg: c("bg"), surface: c("surface"), surface2: c("surface2"), surface3: c("surface3"),
                  line: c("line"), text: c("text"), text2: c("text2"), text3: c("text3"), accent: c("accent"),
                  accentLight: c("accentLight"), accentDeep: c("accentDeep"), onAccent: c("onAccent"), danger: c("danger"),
                  success: c("success"), isLight: p.light)
    }

    /// This theme as a shareable palette.
    var palette: ThemePalette {
        let pairs: [(String, Color)] = [("bg", bg), ("surface", surface), ("surface2", surface2), ("surface3", surface3), ("line", line),
                                        ("text", text), ("text2", text2), ("text3", text3), ("accent", accent), ("accentLight", accentLight),
                                        ("accentDeep", accentDeep), ("onAccent", onAccent), ("danger", danger), ("success", success)]
        return ThemePalette(name: name, light: isLight, colors: Dictionary(uniqueKeysWithValues: pairs.map { ($0.0, $0.1.hexString) }))
    }
}
