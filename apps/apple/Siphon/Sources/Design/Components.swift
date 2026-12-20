import SwiftUI
import SiphonCore

// MARK: - Brand

/// The Siphon drop with its play cutout, drawn from the icon's own geometry (1024 grid).
struct DropShape: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 1024
        let ox = rect.midX - 512 * s, oy = rect.midY - 512 * s
        func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: ox + x * s, y: oy + y * s) }
        var path = Path()
        path.move(to: p(512, 168))
        path.addLine(to: p(713.4, 441.9))
        path.addArc(center: p(512, 590), radius: 250 * s, startAngle: .degrees(-36.3), endAngle: .degrees(216.3), clockwise: false)
        path.closeSubpath()
        var play = Path()
        play.move(to: p(430, 486))
        play.addLine(to: p(430, 694))
        play.addQuadCurve(to: p(463.2, 712.9), control: p(430, 722))
        play.addLine(to: p(639.2, 608.9))
        play.addQuadCurve(to: p(639.2, 571.1), control: p(664, 590))
        play.addLine(to: p(463.2, 467.1))
        play.addQuadCurve(to: p(430, 486), control: p(430, 458))
        play.closeSubpath()
        return path.subtracting(play)
    }
}

struct BrandMark: View {
    var size: CGFloat = 64
    @Environment(\.theme) private var theme
    var body: some View {
        DropShape().fill(theme.brassGradient).frame(width: size, height: size)
            .shadow(color: theme.accentDeep.opacity(0.35), radius: size / 10, y: size / 20)
            .accessibilityLabel("Siphon")
    }
}

// MARK: - Buttons and surfaces

struct PrimaryButtonStyle: ButtonStyle {
    @Environment(\.theme) private var theme
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.ui(.headline))
            .foregroundStyle(theme.onAccent)
            .padding(.horizontal, 22).padding(.vertical, 13)
            .frame(maxWidth: .infinity)
            .background(theme.brassGradient, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .opacity(enabled ? (configuration.isPressed ? 0.85 : 1) : 0.45)
            .scaleEffect(configuration.isPressed ? 0.98 : 1)
            .animation(.spring(duration: 0.2), value: configuration.isPressed)
    }
}

struct SecondaryButtonStyle: ButtonStyle {
    @Environment(\.theme) private var theme
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.ui(.subheadline).weight(.semibold))
            .foregroundStyle(theme.text)
            .padding(.horizontal, 16).padding(.vertical, 11)
            .background(theme.surface3, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(theme.line))
            .opacity(configuration.isPressed ? 0.8 : 1)
    }
}

extension View {
    func card(_ theme: Theme, padding: CGFloat = 16) -> some View {
        self.padding(padding)
            .background(theme.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(theme.line, lineWidth: 1))
    }
}

struct Banner: View {
    enum Kind { case info, warning, error }
    var kind: Kind = .info
    var icon: String
    var text: String
    @Environment(\.theme) private var theme
    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: icon).foregroundStyle(color)
            Text(text).font(.ui(.footnote)).foregroundStyle(theme.text2).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(12)
        .background(color.opacity(0.1), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(color.opacity(0.25)))
    }
    private var color: Color {
        switch kind { case .info: theme.accent; case .warning: theme.accentLight; case .error: theme.danger }
    }
}

struct SectionTitle: View {
    var text: String
    var trailing: String? = nil
    @Environment(\.theme) private var theme
    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(text).font(.display(20)).foregroundStyle(theme.text)
            Spacer()
            if let trailing { Text(trailing).font(.ui(.footnote)).foregroundStyle(theme.text3) }
        }
    }
}

struct EmptyState: View {
    var icon: String
    var title: String
    var message: String
    @Environment(\.theme) private var theme
    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: icon).font(.system(size: 38, weight: .light)).foregroundStyle(theme.accent)
            Text(title).font(.display(20)).foregroundStyle(theme.text)
            Text(message).font(.ui(.subheadline)).foregroundStyle(theme.text2).multilineTextAlignment(.center).frame(maxWidth: 340)
        }
        .padding(40)
        .frame(maxWidth: .infinity)
    }
}

// MARK: - Progress, with a little life in it

/// Download progress as brass liquid with a moving surface.
struct LiquidBar: View {
    var fraction: Double
    var height: CGFloat = 8
    @Environment(\.theme) private var theme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width * max(0, min(1, fraction))
            ZStack(alignment: .leading) {
                Capsule().fill(theme.surface3)
                TimelineView(.animation(minimumInterval: 1 / 30, paused: reduceMotion || fraction >= 1)) { context in
                    let t = context.date.timeIntervalSinceReferenceDate
                    Canvas { ctx, size in
                        guard w > 0 else { return }
                        var path = Path()
                        path.move(to: .zero)
                        let amp = min(2.5, size.height / 3)
                        path.addLine(to: CGPoint(x: max(0, w - amp * 2), y: 0))
                        for y in stride(from: 0.0, through: size.height, by: 1) {
                            let x = w - amp + amp * sin(y / size.height * .pi * 2 + t * 5)
                            path.addLine(to: CGPoint(x: x, y: y))
                        }
                        path.addLine(to: CGPoint(x: 0, y: size.height))
                        path.closeSubpath()
                        ctx.fill(path, with: .linearGradient(Gradient(colors: [theme.accentDeep, theme.accent, theme.accentLight]),
                                                             startPoint: .zero, endPoint: CGPoint(x: max(w, 1), y: 0)))
                    }
                }
                .clipShape(Capsule())
            }
        }
        .frame(height: height)
        .animation(.easeOut(duration: 0.4), value: fraction)
        .accessibilityValue("\(Int(fraction * 100)) percent")
    }
}

/// While the server converts: moving stripes under the server's own percentage.
struct StripeBar: View {
    var fraction: Double?
    var height: CGFloat = 8
    @Environment(\.theme) private var theme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(theme.surface3)
                TimelineView(.animation(minimumInterval: 1 / 30, paused: reduceMotion)) { context in
                    let t = context.date.timeIntervalSinceReferenceDate
                    Canvas { ctx, size in
                        let step: CGFloat = 10
                        let offset = CGFloat((t * 18).truncatingRemainder(dividingBy: Double(step * 2)))
                        var x = -step * 2 + offset
                        while x < size.width + step {
                            var stripe = Path()
                            stripe.move(to: CGPoint(x: x, y: size.height))
                            stripe.addLine(to: CGPoint(x: x + step, y: 0))
                            stripe.addLine(to: CGPoint(x: x + step * 1.6, y: 0))
                            stripe.addLine(to: CGPoint(x: x + step * 0.6, y: size.height))
                            stripe.closeSubpath()
                            ctx.fill(stripe, with: .color(theme.accent.opacity(0.28)))
                            x += step * 2
                        }
                    }
                }
                .clipShape(Capsule())
                if let fraction {
                    Capsule().fill(theme.accent.opacity(0.75)).frame(width: geo.size.width * max(0.02, min(1, fraction)))
                }
            }
        }
        .frame(height: height)
        .animation(.easeOut(duration: 0.5), value: fraction)
    }
}

/// While checking a finished download: a light sweeping across a full bar.
struct SweepBar: View {
    var height: CGFloat = 8
    @Environment(\.theme) private var theme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var body: some View {
        GeometryReader { geo in
            ZStack {
                Capsule().fill(theme.accent.opacity(0.55))
                TimelineView(.animation(minimumInterval: 1 / 30, paused: reduceMotion)) { context in
                    let t = context.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 1.6) / 1.6
                    LinearGradient(colors: [.clear, theme.accentLight.opacity(0.9), .clear], startPoint: .leading, endPoint: .trailing)
                        .frame(width: geo.size.width * 0.35)
                        .offset(x: (geo.size.width * 1.35) * t - geo.size.width * 0.675)
                }
            }
            .clipShape(Capsule())
        }
        .frame(height: height)
    }
}

// MARK: - Posters

struct PosterView: View {
    var request: URLRequest?
    var file: URL? = nil
    var title: String
    var ratio: CGFloat = 2.0 / 3.0
    var corner: CGFloat = 10
    @Environment(\.theme) private var theme
    var body: some View {
        Color.clear
            .aspectRatio(ratio, contentMode: .fit)
            .overlay(RemoteImage(request: request, file: file, fallbackTitle: title))
            .clipShape(RoundedRectangle(cornerRadius: corner, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: corner, style: .continuous).stroke(theme.line.opacity(0.6), lineWidth: 0.5))
    }
}

/// The small badge on a poster that says where its download stands.
struct DownloadBadge: View {
    var record: DownloadRecord?
    var fraction: Double = 0
    @Environment(\.theme) private var theme
    var body: some View {
        if let record {
            ZStack {
                Circle().fill(theme.bg.opacity(0.85))
                switch record.state {
                case .ready:
                    Image(systemName: "checkmark").font(.system(size: 11, weight: .bold)).foregroundStyle(theme.accent)
                case .failed:
                    Image(systemName: "exclamationmark").font(.system(size: 11, weight: .bold)).foregroundStyle(theme.danger)
                case .paused:
                    Image(systemName: "pause.fill").font(.system(size: 9)).foregroundStyle(theme.text2)
                default:
                    Circle().trim(from: 0, to: max(0.04, record.state == .converting ? (record.serverProgress ?? 0) / 100 : fraction))
                        .stroke(theme.accent, style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                        .rotationEffect(.degrees(-90)).padding(4)
                }
            }
            .frame(width: 24, height: 24)
            .transition(.scale.combined(with: .opacity))
        }
    }
}

struct Pill: View {
    var text: String
    var tint: Color? = nil
    @Environment(\.theme) private var theme
    var body: some View {
        Text(text).font(.ui(.caption2).weight(.semibold)).foregroundStyle(tint ?? theme.text2)
            .padding(.horizontal, 7).padding(.vertical, 3)
            .background((tint ?? theme.text3).opacity(0.14), in: Capsule())
    }
}

extension DownloadRecord {
    /// A short line about where this download stands, for lists.
    func statusLine(fraction: Double, bytesDone: Int64) -> String {
        switch state {
        case .queued: return error ?? "Waiting to start"
        case .waitingForServer: return error ?? "Waiting for \(serverName) to start converting"
        case .converting:
            let pct = serverProgress.map { " \(Int($0)) %" } ?? ""
            return "Converting on \(serverName)\(pct)" + (hardwareConversion == true ? " · hardware" : "")
        case .downloading: return error ?? "\(Format.bytes(bytesDone)) of \(Format.bytes(bytesTotal)) · \(Int(fraction * 100)) %"
        case .verifying: return "Checking it plays…"
        case .ready: return "Ready · \(Format.bytes(bytesTotal))"
        case .paused: return "Paused · \(Int(fraction * 100)) %"
        case .failed: return error ?? "Failed"
        }
    }
}
