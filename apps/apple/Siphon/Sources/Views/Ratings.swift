import SwiftUI
import SiphonCore

/// Your stars for a title (saved to the server), with the critics' and audience scores Plex has.
struct RatingRow: View {
    var item: PlexMetadata
    @Environment(Session.self) private var session
    @Environment(LibraryModel.self) private var library
    @Environment(\.theme) private var theme
    /// 0 to 10 in Plex's terms; five stars are 10. Local, so a tap shows at once.
    @State private var mine: Double?
    @State private var failed = false

    var body: some View {
        HStack(spacing: 14) {
            HStack(spacing: 4) {
                ForEach(1...5, id: \.self) { star in
                    let value = Double(star) * 2
                    Button { set(value == (mine ?? item.userRating) ? nil : value) } label: {
                        Image(systemName: (mine ?? item.userRating ?? 0) >= value ? "star.fill" : ((mine ?? item.userRating ?? 0) >= value - 1 ? "star.leadinghalf.filled" : "star"))
                            .font(.ui(.subheadline)).foregroundStyle(theme.accent)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(star) star\(star == 1 ? "" : "s")")
                }
            }
            .disabled(!session.isOnline)
            if let r = item.rating { Pill(text: "Critics \(String(format: "%.1f", r))") }
            if let a = item.audienceRating { Pill(text: "Audience \(String(format: "%.1f", a))") }
            if failed { Text("Couldn't save").font(.ui(.caption)).foregroundStyle(theme.danger) }
        }
        .onAppear { mine = item.userRating }
    }

    private func set(_ value: Double?) {
        let before = mine
        mine = value
        failed = false
        Task {
            guard let client = session.client else { return }
            do {
                try await client.rate(ratingKey: item.ratingKey, rating: value)
                await library.change(item.ratingKey) { $0.userRating = value }
            } catch { mine = before; failed = true }
        }
    }
}
