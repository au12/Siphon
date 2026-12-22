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
        DropShape().fill(theme.brandGradient).frame(width: size, height: size)
            .accessibilityLabel("Siphon")
    }
}

// MARK: - Buttons and surfaces

/// The one thing most people came to do on a screen. `wide` fills the width; otherwise it hugs its label.
struct PrimaryButtonStyle: ButtonStyle {
    var wide = true
    @Environment(\.theme) private var theme
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.ui(.headline)).lineLimit(1)
            .foregroundStyle(theme.onAccent)
            .padding(.horizontal, 20).frame(minHeight: 48)
            .frame(maxWidth: wide ? .infinity : nil)
            .background(theme.accent, in: RoundedRectangle(cornerRadius: theme.radius, style: .continuous))
            .opacity(enabled ? (configuration.isPressed ? 0.8 : 1) : 0.4)
            .contentShape(Rectangle())
    }
}

struct SecondaryButtonStyle: ButtonStyle {
    @Environment(\.theme) private var theme
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.ui(.subheadline).weight(.semibold)).lineLimit(1)
            .foregroundStyle(theme.text)
            .padding(.horizontal, 15).frame(minHeight: 48)
            .background(theme.surface2, in: RoundedRectangle(cornerRadius: theme.radius, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: theme.radius, style: .continuous).stroke(theme.line))
            .opacity(enabled ? (configuration.isPressed ? 0.75 : 1) : 0.4)
            .contentShape(Rectangle())
    }
}

/// A small choice in a row of choices: a filter, a library, a season.
struct ChipStyle: ButtonStyle {
    var on = false
    @Environment(\.theme) private var theme
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.ui(.subheadline).weight(.semibold)).lineLimit(1)
            .foregroundStyle(on ? theme.onAccent : theme.text)
            .padding(.horizontal, 14).frame(minHeight: 38)
            .background(on ? theme.accent : theme.surface2, in: Capsule())
            .overlay(Capsule().stroke(on ? .clear : theme.line))
            .opacity(configuration.isPressed ? 0.75 : 1)
            .contentShape(Capsule())
    }
}

/// Cards and rows that lead somewhere: a slight dim while pressed, nothing else.
struct PressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.opacity(configuration.isPressed ? 0.65 : 1).contentShape(Rectangle())
    }
}

/// A round button for a single symbol, big enough to hit.
struct RoundButtonStyle: ButtonStyle {
    var prominent = false
    var size: CGFloat = 40
    @Environment(\.theme) private var theme
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: size * 0.38, weight: .semibold))
            .foregroundStyle(prominent ? theme.onAccent : theme.text)
            .frame(width: size, height: size)
            .background(prominent ? theme.accent : theme.surface2, in: Circle())
            .opacity(enabled ? (configuration.isPressed ? 0.7 : 1) : 0.35)
            .contentShape(Circle())
    }
}

extension View {
    func card(_ theme: Theme, padding: CGFloat = 16) -> some View {
        self.padding(padding)
            .background(theme.surface, in: RoundedRectangle(cornerRadius: theme.radius, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: theme.radius, style: .continuous).stroke(theme.line, lineWidth: 1))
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

/// Something that needs doing, with the button that does it.
struct Notice: View {
    var kind: Banner.Kind = .info
    var icon: String
    var title: String
    var text: String
    var button: String
    var action: () -> Void
    @Environment(\.theme) private var theme
    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: icon).font(.system(size: 18, weight: .semibold)).foregroundStyle(kind == .error ? theme.danger : theme.accent).frame(width: 26)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.ui(.subheadline).weight(.semibold)).foregroundStyle(theme.text)
                Text(text).font(.ui(.footnote)).foregroundStyle(theme.text2).fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 4)
            Button(button, action: action).buttonStyle(ChipStyle())
        }
        .card(theme, padding: 12)
    }
}

struct SectionTitle: View {
    var text: String
    var trailing: String? = nil
    @Environment(\.theme) private var theme
    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(text).font(.display(21)).foregroundStyle(theme.text)
            Spacer()
            if let trailing { Text(trailing).font(.ui(.footnote)).foregroundStyle(theme.text3) }
        }
        .accessibilityAddTraits(.isHeader)
    }
}

/// A heading whose right side goes to all of it ("See all").
struct SectionLink<V: Hashable>: View {
    var text: String
    var link: String = "See all"
    var value: V
    @Environment(\.theme) private var theme
    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(text).font(.display(21)).foregroundStyle(theme.text).accessibilityAddTraits(.isHeader)
            Spacer()
            NavigationLink(value: value) { SeeAll(text: link) }.buttonStyle(PressStyle())
        }
    }
}

struct SeeAll: View {
    var text: String
    @Environment(\.theme) private var theme
    var body: some View {
        HStack(spacing: 4) {
            Text(text)
            Image(systemName: "chevron.right").font(.system(size: 10, weight: .bold))
        }
        .font(.ui(.footnote).weight(.semibold)).foregroundStyle(theme.text2).padding(.vertical, 6)
    }
}

struct EmptyState: View {
    var icon: String
    var title: String
    var message: String
    var button: String? = nil
    var action: (() -> Void)? = nil
    @Environment(\.theme) private var theme
    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: icon).font(.system(size: 34, weight: .regular)).foregroundStyle(theme.accent)
                .frame(width: 84, height: 84).background(theme.surface2, in: Circle())
            Text(title).font(.display(22)).foregroundStyle(theme.text).multilineTextAlignment(.center)
            Text(message).font(.ui(.subheadline)).foregroundStyle(theme.text2).multilineTextAlignment(.center).frame(maxWidth: 360)
            if let button, let action { Button(button, action: action).buttonStyle(PrimaryButtonStyle(wide: false)).padding(.top, 6) }
        }
        .padding(36)
        .frame(maxWidth: .infinity)
    }
}

/// A small thin bar: how far someone got, or how full something is.
struct ThinBar: View {
    var fraction: Double
    var height: CGFloat = 4
    var tint: Color? = nil
    @Environment(\.theme) private var theme
    var body: some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(theme.surface3)
                Capsule().fill(tint ?? theme.accent).frame(width: g.size.width * max(0, min(1, fraction)))
            }
        }
        .frame(height: height)
    }
}

// MARK: - Progress

/// Download progress.
struct LiquidBar: View {
    var fraction: Double
    var height: CGFloat = 8
    var body: some View {
        ThinBar(fraction: fraction, height: height)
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

/// Where a title's download stands: a green check once it's on this device, a ring while it's on its way.
struct DeviceBadge: View {
    var serverId: String?
    var ratingKey: String
    var size: CGFloat = 24
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    var body: some View {
        if let serverId {
            let id = DownloadRecord.makeId(serverId: serverId, ratingKey: ratingKey)
            if let mark = downloads.marks.items[id] {
                Group {
                    switch mark {
                    case .ready: symbol("checkmark", theme.success, theme.bg)
                    case .failed: symbol("exclamationmark", theme.danger, theme.bg)
                    case .paused: symbol("pause.fill", theme.surface3, theme.text)
                    case .working: DownloadRing(id: id, size: size)
                    }
                }
                .accessibilityLabel(label(mark))
            }
        }
    }

    private func symbol(_ name: String, _ fill: Color, _ ink: Color) -> some View {
        Image(systemName: name).font(.system(size: size * 0.46, weight: .bold)).foregroundStyle(ink)
            .frame(width: size, height: size).background(fill, in: Circle())
    }

    private func label(_ mark: DeviceMarks.Mark) -> String {
        switch mark { case .ready: "Downloaded"; case .failed: "Download failed"; case .paused: "Download paused"; case .working: "Downloading" }
    }
}

/// The ring for a download under way, on its own so only it redraws as bytes arrive.
struct DownloadRing: View {
    var id: String
    var size: CGFloat = 24
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    var body: some View {
        let r = downloads.record(id)
        let f = r.map { $0.state == .converting ? ($0.serverProgress ?? 0) / 100 : downloads.fraction($0) } ?? 0
        ZStack {
            Circle().fill(theme.bg.opacity(0.88))
            Circle().stroke(theme.surface3, lineWidth: 2.5).padding(3)
            Circle().trim(from: 0, to: max(0.05, f)).stroke(theme.accent, style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                .rotationEffect(.degrees(-90)).padding(3)
            Image(systemName: "arrow.down").font(.system(size: size * 0.34, weight: .bold)).foregroundStyle(theme.text)
        }
        .frame(width: size, height: size)
    }
}

/// How many of a show's episodes are on this device.
struct ShowBadge: View {
    var serverId: String?
    var show: PlexMetadata
    @Environment(DownloadManager.self) private var downloads
    @Environment(\.theme) private var theme
    var body: some View {
        let n = serverId.map { downloads.marks.ready(server: $0, show: show.ratingKey) } ?? 0
        if n > 0 {
            HStack(spacing: 3) {
                Image(systemName: n >= (show.leafCount ?? .max) ? "checkmark" : "arrow.down").font(.system(size: 9, weight: .heavy))
                Text("\(n)").font(.ui(size: 12, weight: .bold))
            }
            .foregroundStyle(theme.bg).padding(.horizontal, 7).frame(height: 22).background(theme.success, in: Capsule())
            .accessibilityLabel("\(n) episodes downloaded")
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

/// Buttons side by side, going on to a next line when they don't fit, so none is ever off the edge of the screen.
struct FlowRow: Layout {
    var spacing: CGFloat = 10

    private func lines(_ width: CGFloat, _ subviews: Subviews) -> [(height: CGFloat, items: [(index: Int, size: CGSize)])] {
        var lines: [(height: CGFloat, items: [(index: Int, size: CGSize)])] = []
        var used: CGFloat = 0
        for (i, view) in subviews.enumerated() {
            let size = view.sizeThatFits(.unspecified)
            if lines.isEmpty || used + spacing + size.width > width {
                lines.append((size.height, [(i, size)]))
                used = size.width
            } else {
                lines[lines.count - 1].items.append((i, size))
                lines[lines.count - 1].height = max(lines[lines.count - 1].height, size.height)
                used += spacing + size.width
            }
        }
        return lines
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let all = lines(proposal.width ?? .infinity, subviews)
        let width = all.map { line in line.items.reduce(0) { $0 + $1.size.width } + spacing * CGFloat(line.items.count - 1) }.max() ?? 0
        return CGSize(width: width, height: all.reduce(0) { $0 + $1.height } + spacing * CGFloat(max(all.count - 1, 0)))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for line in lines(bounds.width, subviews) {
            var x = bounds.minX
            for item in line.items {
                subviews[item.index].place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(item.size))
                x += item.size.width + spacing
            }
            y += line.height + spacing
        }
    }
}
