import Foundation

// Custom themes and subtitle styles. These follow spec/reference.py exactly (derive_theme, theme_checks,
// theme_json, theme_link, parse_theme, subtitle_mpv); spec/style-cases.json holds the shared cases.

// MARK: - Themes

/// A whole theme palette as hex colours, shared between devices as a file or a link.
public struct ThemePalette: Codable, Hashable, Sendable {
    public static let keys = ["bg", "surface", "surface2", "surface3", "line", "text", "text2", "text3",
                              "accent", "accentLight", "accentDeep", "onAccent", "danger", "success"]
    public var name: String
    public var light: Bool
    /// Every key in `keys`, as "#RRGGBB".
    public var colors: [String: String]

    public init(name: String, light: Bool, colors: [String: String]) { self.name = name; self.light = light; self.colors = colors }

    public func color(_ key: String) -> String { colors[key] ?? "#000000" }
}

public struct RGB: Hashable, Sendable {
    public var r: Int, g: Int, b: Int
    public init(_ r: Int, _ g: Int, _ b: Int) { self.r = r; self.g = g; self.b = b }
}

public enum ThemeError: String, Error, Sendable {
    case badLink = "bad-link"
    case notATheme = "not-a-theme"
    case missingColors = "missing-colors"

    public var message: String {
        switch self {
        case .badLink: return "That theme link is damaged."
        case .notATheme: return "That isn't a Siphon theme."
        case .missingColors: return "That theme is missing some of its colours."
        }
    }
}

public enum ThemeMath {
    static let darkInk = RGB(0x15, 0x12, 0x0A)
    static let white = RGB(255, 255, 255)
    static let black = RGB(0, 0, 0)
    public static let linkPrefix = "siphon://theme/"

    public static func parseHex(_ value: String?) -> RGB? {
        guard var s = value?.trimmingCharacters(in: .whitespacesAndNewlines) else { return nil }
        if s.hasPrefix("#") { s.removeFirst() }
        guard s.count == 6, s.allSatisfy({ $0.isHexDigit && $0.isASCII }), let v = UInt32(s, radix: 16) else { return nil }
        return RGB(Int((v >> 16) & 0xFF), Int((v >> 8) & 0xFF), Int(v & 0xFF))
    }

    public static func hex(_ c: RGB) -> String { String(format: "#%02X%02X%02X", c.r, c.g, c.b) }

    public static func mix(_ a: RGB, _ b: RGB, _ t: Double) -> RGB {
        RGB(rnd(Double(a.r) + Double(b.r - a.r) * t), rnd(Double(a.g) + Double(b.g - a.g) * t), rnd(Double(a.b) + Double(b.b - a.b) * t))
    }

    static func linear(_ c: Int) -> Double {
        let x = Double(c) / 255.0
        return x <= 0.04045 ? x / 12.92 : pow((x + 0.055) / 1.055, 2.4)
    }

    public static func luminance(_ c: RGB) -> Double { 0.2126 * linear(c.r) + 0.7152 * linear(c.g) + 0.0722 * linear(c.b) }

    public static func contrast(_ a: RGB, _ b: RGB) -> Double {
        let la = luminance(a), lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    static func round2(_ x: Double) -> Double { Double(rnd(x * 100)) / 100.0 }

    public static let minimums: [(String, Double)] = [("text", 4.5), ("text2", 4.5), ("text3", 3.0), ("accent", 3.0), ("onAccent", 4.5)]

    /// Contrast ratios (rounded to 2 places) and the keys that fall short of WCAG's guidance.
    public static func checks(_ colors: [String: String]) -> (checks: [String: Double], warnings: [String]) {
        func c(_ k: String) -> RGB { parseHex(colors[k]) ?? black }
        let checks: [String: Double] = [
            "text": round2(contrast(c("text"), c("bg"))),
            "text2": round2(contrast(c("text2"), c("bg"))),
            "text3": round2(contrast(c("text3"), c("bg"))),
            "accent": round2(contrast(c("accent"), c("bg"))),
            "onAccent": round2(contrast(c("onAccent"), c("accent"))),
        ]
        return (checks, minimums.filter { checks[$0.0]! < $0.1 }.map(\.0))
    }

    /// Control characters dropped, spaces trimmed, at most 40 characters (Unicode code points).
    public static func cleanName(_ name: String?) -> String {
        var scalars = String.UnicodeScalarView((name ?? "").unicodeScalars.filter { $0.value >= 32 && $0.value != 127 })
        func trim(_ s: String.UnicodeScalarView) -> String.UnicodeScalarView {
            var v = Array(s)
            while v.first == " " { v.removeFirst() }
            while v.last == " " { v.removeLast() }
            return String.UnicodeScalarView(v)
        }
        scalars = trim(scalars)
        if scalars.count > 40 { scalars = trim(String.UnicodeScalarView(scalars.prefix(40))) }
        let s = String(scalars)
        return s.isEmpty ? "Custom" : s
    }

    /// A whole palette from four picked colours: background, surface, text and accent.
    public static func derive(name: String?, bg: RGB, surface: RGB, text: RGB, accent: RGB) -> ThemePalette {
        let light = luminance(bg) > 0.4
        let on = contrast(darkInk, accent) >= contrast(white, accent) ? darkInk : white
        let colors: [String: RGB] = [
            "bg": bg, "surface": surface,
            "surface2": mix(surface, text, 0.04), "surface3": mix(surface, text, 0.08), "line": mix(surface, text, 0.14),
            "text": text, "text2": mix(text, bg, 0.30), "text3": mix(text, bg, 0.42),
            "accent": accent, "accentLight": mix(accent, white, 0.45), "accentDeep": mix(accent, black, 0.35),
            "onAccent": on,
            "danger": light ? RGB(0xB8, 0x44, 0x2F) : RGB(0xE8, 0x73, 0x5F),
            "success": light ? RGB(0x3E, 0x7D, 0x4C) : RGB(0x8F, 0xC7, 0x9A),
        ]
        return ThemePalette(name: cleanName(name), light: light, colors: colors.mapValues(hex))
    }

    /// The canonical compact form shared between devices: fixed key order, no spaces.
    public static func json(_ t: ThemePalette) -> String {
        let name = t.name.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"")
        let colors = ThemePalette.keys.map { "\"\($0)\":\"\(t.color($0))\"" }.joined(separator: ",")
        return "{\"siphonTheme\":1,\"name\":\"\(name)\",\"colors\":{\(colors)}}"
    }

    public static func link(_ t: ThemePalette) -> String {
        let code = Data(json(t).utf8).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        return linkPrefix + code
    }

    /// Reads a theme file or link. Missing shades are derived from the four base colours.
    public static func parse(_ input: String) -> Result<ThemePalette, ThemeError> {
        var text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.hasPrefix(linkPrefix) {
            let code = String(text.dropFirst(linkPrefix.count))
            let alphabet = Set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_")
            guard !code.isEmpty, code.allSatisfy({ alphabet.contains($0) }), code.count % 4 != 1 else { return .failure(.badLink) }
            var b64 = code.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
            b64 += String(repeating: "=", count: (4 - b64.count % 4) % 4)
            guard let data = Data(base64Encoded: b64), let decoded = String(data: data, encoding: .utf8) else { return .failure(.badLink) }
            text = decoded
        }
        guard let data = text.data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return .failure(.notATheme) }
        guard let version = obj["siphonTheme"] as? NSNumber, isInteger(version), version.intValue == 1,
              let raw = obj["colors"] as? [String: Any] else { return .failure(.notATheme) }
        func color(_ k: String) -> RGB? { parseHex(raw[k] as? String) }
        guard let bg = color("bg"), let surface = color("surface"), let text = color("text"), let accent = color("accent") else {
            return .failure(.missingColors)
        }
        var theme = derive(name: obj["name"] as? String ?? "", bg: bg, surface: surface, text: text, accent: accent)
        for k in ThemePalette.keys { if let v = color(k) { theme.colors[k] = hex(v) } }
        theme.light = luminance(parseHex(theme.colors["bg"]) ?? black) > 0.4
        return .success(theme)
    }

    /// JSON numbers that are whole numbers (not booleans, not decimals).
    static func isInteger(_ n: NSNumber) -> Bool {
        let type = String(cString: n.objCType)
        return !["c", "B", "d", "f"].contains(type)
    }
}

// MARK: - Subtitle style

public struct SubtitleStyle: Codable, Hashable, Sendable {
    /// Percent of the normal size, 50–200.
    public var size: Int
    /// "sans", "serif", "rounded" or "mono".
    public var font: String
    public var color: String
    /// "outline", "shadow", "box" or "none".
    public var edge: String
    public var edgeColor: String
    /// Background opacity for "box", percent.
    public var boxOpacity: Int
    /// Steps up from the bottom, 0–10.
    public var lift: Int
    public var bold: Bool
    /// Also restyle subtitles that bring their own styling (ASS).
    public var overrideStyled: Bool

    public init(size: Int = 100, font: String = "sans", color: String = "#FFFFFF", edge: String = "outline", edgeColor: String = "#000000",
                boxOpacity: Int = 75, lift: Int = 0, bold: Bool = false, overrideStyled: Bool = false) {
        self.size = size; self.font = font; self.color = color; self.edge = edge; self.edgeColor = edgeColor
        self.boxOpacity = boxOpacity; self.lift = lift; self.bold = bold; self.overrideStyled = overrideStyled
    }

    enum CodingKeys: String, CodingKey { case size, font, color, edge, edgeColor, boxOpacity, lift, bold, overrideStyled }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        size = try c.decodeIfPresent(Int.self, forKey: .size) ?? 100
        font = try c.decodeIfPresent(String.self, forKey: .font) ?? "sans"
        color = try c.decodeIfPresent(String.self, forKey: .color) ?? "#FFFFFF"
        edge = try c.decodeIfPresent(String.self, forKey: .edge) ?? "outline"
        edgeColor = try c.decodeIfPresent(String.self, forKey: .edgeColor) ?? "#000000"
        boxOpacity = try c.decodeIfPresent(Int.self, forKey: .boxOpacity) ?? 75
        lift = try c.decodeIfPresent(Int.self, forKey: .lift) ?? 0
        bold = try c.decodeIfPresent(Bool.self, forKey: .bold) ?? false
        overrideStyled = try c.decodeIfPresent(Bool.self, forKey: .overrideStyled) ?? false
    }

    public var clampedSize: Int { min(200, max(50, size)) }
    public var clampedLift: Int { min(10, max(0, lift)) }
    public var clampedOpacity: Int { min(100, max(0, boxOpacity)) }

    /// mpv options in the order they are set (mpv 0.39 or newer names).
    public var mpvOptions: [(String, String)] {
        let colorHex = ThemeMath.parseHex(color).map(ThemeMath.hex) ?? "#FFFFFF"
        let edgeRGB = ThemeMath.parseHex(edgeColor) ?? RGB(0, 0, 0)
        var opts: [(String, String)] = [("sub-scale", "\(clampedSize / 100).\(String(format: "%02d", clampedSize % 100))"),
                                        ("sub-color", colorHex), ("sub-bold", bold ? "yes" : "no")]
        switch edge {
        case "box":
            opts += [("sub-border-style", "background-box"), ("sub-outline-size", "0"), ("sub-shadow-offset", "4"),
                     ("sub-back-color", SubtitleStyle.alphaHex(edgeRGB, clampedOpacity))]
        case "shadow":
            opts += [("sub-border-style", "outline-and-shadow"), ("sub-outline-size", "0"), ("sub-shadow-offset", "2"),
                     ("sub-back-color", SubtitleStyle.alphaHex(edgeRGB, 80))]
        case "none":
            opts += [("sub-border-style", "outline-and-shadow"), ("sub-outline-size", "0"), ("sub-shadow-offset", "0")]
        default:
            opts += [("sub-border-style", "outline-and-shadow"), ("sub-outline-size", "2.5"), ("sub-shadow-offset", "0"),
                     ("sub-outline-color", ThemeMath.hex(edgeRGB))]
        }
        opts.append(("sub-margin-y", String(22 + clampedLift * 16)))
        opts.append(("sub-ass-override", overrideStyled ? "force" : "scale"))
        return opts
    }

    static func alphaHex(_ c: RGB, _ opacity: Int) -> String {
        String(format: "#%02X%02X%02X%02X", rnd(Double(opacity) * 255 / 100.0), c.r, c.g, c.b)
    }

    /// Older mpv (before 0.39) names for options that were renamed; used when a new name is refused.
    public static let legacyNames = ["sub-outline-size": "sub-border-size", "sub-outline-color": "sub-border-color"]
}
