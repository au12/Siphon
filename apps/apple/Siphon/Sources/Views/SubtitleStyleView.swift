import SwiftUI
import SiphonCore

/// How subtitles look, on mpv and the built-in player alike, with a live preview.
struct SubtitleStyleView: View {
    @Environment(Preferences.self) private var prefs
    @Environment(\.theme) private var theme

    var body: some View {
        @Bindable var prefs = prefs
        let style = prefs.subtitleStyle
        Form {
            Section {
                ZStack {
                    LinearGradient(colors: [Color(red: 0.16, green: 0.22, blue: 0.27), Color(red: 0.42, green: 0.36, blue: 0.24)],
                                   startPoint: .topLeading, endPoint: .bottomTrailing)
                    GeometryReader { g in
                        VStack {
                            Spacer()
                            SubtitleText(text: "The tide comes back for everyone.\nEven the lighthouse keeper.", style: style, height: g.size.height)
                                .padding(.horizontal, 16)
                                .padding(.bottom, g.size.height * (0.06 + Double(style.clampedLift) * 0.035))
                        }
                        .frame(maxWidth: .infinity)
                    }
                }
                .aspectRatio(16 / 9, contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                .listRowInsets(EdgeInsets())
                .listRowBackground(Color.clear)
            }
            Section {
                VStack(alignment: .leading) {
                    Text("Size · \(style.clampedSize) %")
                    Slider(value: Binding(get: { Double(prefs.subtitleStyle.size) }, set: { prefs.subtitleStyle.size = Int($0) }), in: 50...200, step: 10)
                }
                Picker("Font", selection: $prefs.subtitleStyle.font) {
                    Text("Sans serif").tag("sans")
                    Text("Serif").tag("serif")
                    Text("Rounded").tag("rounded")
                    Text("Monospaced").tag("mono")
                }
                ColorPicker("Colour", selection: Binding(get: { Color(hex: prefs.subtitleStyle.color) ?? .white },
                                                         set: { prefs.subtitleStyle.color = $0.hexString }), supportsOpacity: false)
                Toggle("Bold", isOn: $prefs.subtitleStyle.bold)
                Picker("Edge", selection: $prefs.subtitleStyle.edge) {
                    Text("Outline").tag("outline")
                    Text("Drop shadow").tag("shadow")
                    Text("Background box").tag("box")
                    Text("None").tag("none")
                }
                if style.edge != "none" {
                    ColorPicker(style.edge == "box" ? "Box colour" : "Edge colour",
                                selection: Binding(get: { Color(hex: prefs.subtitleStyle.edgeColor) ?? .black },
                                                   set: { prefs.subtitleStyle.edgeColor = $0.hexString }), supportsOpacity: false)
                }
                if style.edge == "box" {
                    VStack(alignment: .leading) {
                        Text("Box opacity · \(style.clampedOpacity) %")
                        Slider(value: Binding(get: { Double(prefs.subtitleStyle.boxOpacity) }, set: { prefs.subtitleStyle.boxOpacity = Int($0) }), in: 0...100, step: 5)
                    }
                }
                VStack(alignment: .leading) {
                    Text(style.clampedLift == 0 ? "Position · bottom" : "Position · \(style.clampedLift) up")
                    Slider(value: Binding(get: { Double(prefs.subtitleStyle.lift) }, set: { prefs.subtitleStyle.lift = Int($0) }), in: 0...10, step: 1)
                }
                Toggle("Also restyle subtitles with their own styling", isOn: $prefs.subtitleStyle.overrideStyled)
            } footer: {
                Text("Styled subtitles (ASS, often used for anime and signs) keep their own look unless you restyle them; they still follow the size. Timing can be adjusted while watching, from the subtitles menu.")
            }
            .listRowBackground(theme.surface)
            Section {
                Button("Reset to the default") { prefs.subtitleStyle = SubtitleStyle() }
            }
            .listRowBackground(theme.surface)
        }
        .formStyle(.grouped)
        .scrollContentBackground(.hidden)
        .background(theme.bg.ignoresSafeArea())
        .navigationTitle("Subtitles")
        .inlineTitle()
    }
}
