import SwiftUI
import CoreImage
import CoreImage.CIFilterBuiltins
import UniformTypeIdentifiers
import SiphonCore
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// Make your own theme from four colours; Siphon works out the rest and checks it stays readable. Free, like every theme.
struct ThemeEditor: View {
    @Environment(Preferences.self) private var prefs
    @Environment(AppModel.self) private var app
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss

    @State private var name = ""
    @State private var bg = Color.black
    @State private var surface = Color.black
    @State private var text = Color.white
    @State private var accent = Color.orange
    @State private var loaded = false

    private var palette: ThemePalette {
        func rgb(_ c: Color) -> RGB { ThemeMath.parseHex(c.hexString) ?? RGB(0, 0, 0) }
        return ThemeMath.derive(name: name, bg: rgb(bg), surface: rgb(surface), text: rgb(text), accent: rgb(accent))
    }

    var body: some View {
        let p = palette
        let preview = Theme(palette: p)
        let warnings = ThemeMath.checks(p.colors).warnings
        Form {
            Section {
                ThemePreview(theme: preview)
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
            }
            Section {
                TextField("Name", text: $name)
                ColorPicker("Background", selection: $bg, supportsOpacity: false)
                ColorPicker("Cards", selection: $surface, supportsOpacity: false)
                ColorPicker("Text", selection: $text, supportsOpacity: false)
                ColorPicker("Accent", selection: $accent, supportsOpacity: false)
            } footer: {
                Text("Siphon works out the other shades (secondary text, lines, button text) from these four.")
            }
            .listRowBackground(theme.surface)
            if !warnings.isEmpty {
                Section {
                    ForEach(warnings, id: \.self) { w in
                        Label(Self.warning(w), systemImage: "eye.trianglebadge.exclamationmark").font(.ui(.footnote)).foregroundStyle(theme.danger)
                    }
                }
                .listRowBackground(theme.surface)
            }
            Section {
                Button { use(p) } label: { Label("Use this theme", systemImage: "checkmark.circle") }
                ShareLink(item: ThemeMath.link(p), subject: Text("A Siphon theme: \(p.name)"),
                          message: Text("Open this link on a device with Siphon to add the \"\(p.name)\" theme.")) {
                    Label("Share this theme", systemImage: "square.and.arrow.up")
                }
                if let qr = QRCode.image(for: ThemeMath.link(p)) {
                    HStack {
                        Spacer()
                        qr.interpolation(.none).resizable().scaledToFit().frame(width: 180, height: 180)
                            .padding(10).background(.white, in: RoundedRectangle(cornerRadius: 12))
                        Spacer()
                    }
                    .accessibilityLabel("QR code of the theme link")
                }
            } footer: {
                Text("Another device can scan the code with its camera, or open the link, to add this theme to Siphon.")
            }
            .listRowBackground(theme.surface)
        }
        .formStyle(.grouped)
        .scrollContentBackground(.hidden)
        .background(theme.bg.ignoresSafeArea())
        .navigationTitle("Your theme")
        .inlineTitle()
        .onAppear(perform: load)
    }

    static func warning(_ key: String) -> String {
        switch key {
        case "text": return "Text may be hard to read on this background."
        case "text2", "text3": return "Secondary text may be hard to read on this background."
        case "accent": return "The accent may be hard to see on this background."
        default: return "Text on buttons may be hard to read."
        }
    }

    private func load() {
        guard !loaded else { return }
        loaded = true
        let start = prefs.customTheme ?? prefs.theme.palette
        name = prefs.customTheme?.name ?? "My theme"
        bg = Color(hex: start.color("bg")) ?? .black
        surface = Color(hex: start.color("surface")) ?? .black
        text = Color(hex: start.color("text")) ?? .white
        accent = Color(hex: start.color("accent")) ?? .orange
    }

    private func use(_ p: ThemePalette) {
        prefs.customTheme = p
        prefs.themeId = "custom"
        app.show("Using \(p.name)")
    }
}

/// A small mock of Siphon's screens in a theme, so a change can be judged before using it.
struct ThemePreview: View {
    var theme: Theme

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                DropShape().fill(theme.brassGradient).frame(width: 22, height: 28)
                Text("Siphon").font(.display(20)).foregroundStyle(theme.text)
                Spacer()
                Text("Ready").font(.ui(.caption).weight(.semibold)).foregroundStyle(theme.onAccent)
                    .padding(.horizontal, 10).padding(.vertical, 5).background(theme.brassGradient, in: Capsule())
            }
            HStack(spacing: 12) {
                RoundedRectangle(cornerRadius: 8).fill(theme.surface3).frame(width: 46, height: 66)
                VStack(alignment: .leading, spacing: 5) {
                    Text("The Long Exposure").font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text)
                    Text("1080p · HEVC · 2.1 GB").font(.ui(.caption)).foregroundStyle(theme.text2)
                    Capsule().fill(theme.surface3).frame(height: 5).overlay(alignment: .leading) {
                        Capsule().fill(theme.accent).frame(width: 120, height: 5)
                    }
                    Text("Checked to play").font(.ui(.caption2)).foregroundStyle(theme.text3)
                }
            }
            .padding(12)
            .background(theme.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(theme.line))
        }
        .padding(16)
        .background(theme.bg, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .padding(.vertical, 6)
    }
}

/// Adds a theme someone shared: a link, the theme file's text, or the file itself.
struct ThemeImportView: View {
    var initialText: String = ""
    @Environment(Preferences.self) private var prefs
    @Environment(AppModel.self) private var app
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var picking = false

    private var result: Result<ThemePalette, ThemeError>? {
        text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : ThemeMath.parse(text)
    }

    private var failure: String? {
        if case .failure(let e)? = result { return e.message }
        return nil
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Paste a theme link or file", text: $text, axis: .vertical).lineLimit(3...6)
                    HStack {
                        Button("Paste") { if let s = Clipboard.string { text = s } }
                        Spacer()
                        Button("Open a file…") { picking = true }
                    }
                    .buttonStyle(.borderless)
                }
                .listRowBackground(theme.surface)
                if let parsed = try? result?.get() {
                    Section("Preview") {
                        ThemePreview(theme: Theme(palette: parsed)).listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
                        Button { use(parsed) } label: { Label("Use \(parsed.name)", systemImage: "checkmark.circle") }
                            .listRowBackground(theme.surface)
                    }
                } else if let message = failure {
                    Section { Label(message, systemImage: "xmark.octagon").foregroundStyle(theme.danger) }.listRowBackground(theme.surface)
                }
            }
            .formStyle(.grouped)
            .scrollContentBackground(.hidden)
            .background(theme.bg.ignoresSafeArea())
            .navigationTitle("Add a theme")
            .inlineTitle()
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .fileImporter(isPresented: $picking, allowedContentTypes: [.json, .plainText, .data]) { picked in
                guard case .success(let url) = picked else { return }
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                if let data = try? Data(contentsOf: url), data.count < 64_000, let s = String(data: data, encoding: .utf8) { text = s }
            }
        }
        .frame(minWidth: 420, minHeight: 480)
        .onAppear { if text.isEmpty { text = initialText } }
    }

    private func use(_ p: ThemePalette) {
        prefs.customTheme = p
        prefs.themeId = "custom"
        app.show("Using \(p.name)")
        dismiss()
    }
}

enum QRCode {
    /// A crisp QR code image of `text`, or nil if it's too long for one.
    static func image(for text: String) -> Image? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 8, y: 8)),
              let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        #if os(iOS)
        return Image(uiImage: UIImage(cgImage: cg))
        #else
        return Image(nsImage: NSImage(cgImage: cg, size: NSSize(width: output.extent.width, height: output.extent.height)))
        #endif
    }
}

enum Clipboard {
    static var string: String? {
        #if os(iOS)
        return UIPasteboard.general.string
        #else
        return NSPasteboard.general.string(forType: .string)
        #endif
    }
}
