import SwiftUI
import SiphonCore

/// Subtitle text drawn by Siphon (for sidecar files on the built-in player, and the style preview), in the chosen style.
struct SubtitleText: View {
    var text: String
    var style: SubtitleStyle
    /// Height of the picture the subtitles sit on; sizes scale with it.
    var height: CGFloat

    var body: some View {
        let size = max(11, height * 0.052) * CGFloat(style.clampedSize) / 100
        let color = Color(hex: style.color) ?? .white
        let edge = Color(hex: style.edgeColor) ?? .black
        let base = Text(text)
            .font(.system(size: size, weight: style.bold ? .bold : .semibold, design: design))
            .multilineTextAlignment(.center)
            .lineSpacing(size * 0.08)
        Group {
            switch style.edge {
            case "box":
                base.foregroundStyle(color)
                    .padding(.horizontal, size * 0.35).padding(.vertical, size * 0.12)
                    .background(edge.opacity(Double(style.clampedOpacity) / 100), in: RoundedRectangle(cornerRadius: size * 0.18))
            case "shadow":
                base.foregroundStyle(color).shadow(color: edge.opacity(0.85), radius: size * 0.08, x: 0, y: size * 0.07)
            case "none":
                base.foregroundStyle(color)
            default:
                // An outline: the text drawn in the edge colour around itself, then on top.
                ZStack {
                    ForEach(0..<8, id: \.self) { i in
                        let angle = Double(i) * .pi / 4
                        base.foregroundStyle(edge).offset(x: cos(angle) * size * 0.06, y: sin(angle) * size * 0.06)
                    }
                    base.foregroundStyle(color)
                }
            }
        }
        .accessibilityLabel(text)
    }

    private var design: Font.Design {
        switch style.font {
        case "serif": return .serif
        case "rounded": return .rounded
        case "mono": return .monospaced
        default: return .default
        }
    }
}

/// Subtitles over the built-in player: the cue at the playhead, shifted by the timing offset.
struct SubtitleOverlay: View {
    var model: PlayerModel

    var body: some View {
        GeometryReader { g in
            TimelineView(.periodic(from: .now, by: 0.1)) { _ in
                let text = model.overlayText()
                VStack {
                    Spacer()
                    if !text.isEmpty {
                        // Sized by the picture's height in landscape; in portrait by the width, so a phone held
                        // upright doesn't get subtitles taller than the letterboxed picture.
                        SubtitleText(text: text, style: model.subtitleStyle, height: min(g.size.height, g.size.width * 0.75))
                            .padding(.horizontal, g.size.width * 0.08)
                            .padding(.bottom, g.size.height * (0.06 + Double(model.subtitleStyle.clampedLift) * 0.035))
                    }
                }
                .frame(maxWidth: .infinity)
            }
        }
        .allowsHitTesting(false)
    }
}
