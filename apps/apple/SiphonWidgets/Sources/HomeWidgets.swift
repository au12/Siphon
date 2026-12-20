import SwiftUI
import UIKit
import WidgetKit

private let brass = Color(red: 0.79, green: 0.64, blue: 0.36)
private let forest = Color(red: 0.04, green: 0.09, blue: 0.07)
private let forest2 = Color(red: 0.08, green: 0.15, blue: 0.12)
private let cream = Color(red: 0.95, green: 0.93, blue: 0.87)

struct SnapshotEntry: TimelineEntry {
    var date: Date
    var snapshot: WidgetSnapshot
}

/// The app writes a new snapshot and reloads the widgets when something changes, so the timeline is a single entry.
struct SnapshotProvider: TimelineProvider {
    func placeholder(in context: Context) -> SnapshotEntry { SnapshotEntry(date: Date(), snapshot: .placeholder) }
    func getSnapshot(in context: Context, completion: @escaping (SnapshotEntry) -> Void) {
        completion(SnapshotEntry(date: Date(), snapshot: context.isPreview ? .placeholder : (WidgetSnapshot.load() ?? WidgetSnapshot())))
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<SnapshotEntry>) -> Void) {
        completion(Timeline(entries: [SnapshotEntry(date: Date(), snapshot: WidgetSnapshot.load() ?? WidgetSnapshot())], policy: .never))
    }
}

/// What to watch next, offline: in-progress downloads first, then new ones. Tapping one plays it.
struct KeepWatchingWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "KeepWatching", provider: SnapshotProvider()) { entry in
            KeepWatchingView(snapshot: entry.snapshot)
                .containerBackground(forest, for: .widget)
        }
        .configurationDisplayName("Keep watching")
        .description("Your downloads to watch next, ready to play without a connection.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

struct KeepWatchingView: View {
    var snapshot: WidgetSnapshot
    @Environment(\.widgetFamily) private var family

    var body: some View {
        if snapshot.items.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                Image(systemName: "drop").font(.title2).foregroundStyle(brass)
                Spacer()
                Text("Nothing to watch offline yet").font(.headline).foregroundStyle(cream)
                Text("Download something in Siphon.").font(.caption).foregroundStyle(cream.opacity(0.7))
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
            .widgetURL(URL(string: "siphon://home"))
        } else if family == .systemSmall, let item = snapshot.items.first {
            ZStack(alignment: .bottomLeading) {
                poster(item).frame(maxWidth: .infinity, maxHeight: .infinity).clipped()
                LinearGradient(colors: [.clear, .black.opacity(0.85)], startPoint: .center, endPoint: .bottom)
                VStack(alignment: .leading, spacing: 3) {
                    Text(item.title).font(.subheadline.weight(.semibold)).foregroundStyle(cream).lineLimit(2)
                    if let s = item.subtitle { Text(s).font(.caption2).foregroundStyle(cream.opacity(0.75)) }
                    if item.progress > 0 { ProgressView(value: item.progress).tint(brass) }
                }
                .padding(12)
            }
            .widgetURL(URL(string: "siphon://play/\(item.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? item.id)"))
        } else {
            let count = family == .systemLarge ? 4 : 2
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("Keep watching").font(.caption.weight(.semibold)).foregroundStyle(brass)
                    Spacer()
                    Text("\(snapshot.readyCount) ready").font(.caption2).foregroundStyle(cream.opacity(0.6))
                }
                ForEach(snapshot.items.prefix(count)) { item in
                    Link(destination: URL(string: "siphon://play/\(item.id.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? item.id)")!) {
                        HStack(spacing: 10) {
                            poster(item).frame(width: 34, height: 50).clipShape(RoundedRectangle(cornerRadius: 5))
                            VStack(alignment: .leading, spacing: 3) {
                                Text(item.title).font(.subheadline.weight(.semibold)).foregroundStyle(cream).lineLimit(1)
                                if let s = item.subtitle { Text(s).font(.caption2).foregroundStyle(cream.opacity(0.7)).lineLimit(1) }
                                if item.progress > 0 { ProgressView(value: item.progress).tint(brass) }
                            }
                            Spacer(minLength: 0)
                            Image(systemName: "play.fill").font(.caption).foregroundStyle(brass)
                        }
                    }
                }
                Spacer(minLength: 0)
            }
        }
    }

    @ViewBuilder private func poster(_ item: WidgetSnapshot.Item) -> some View {
        if let url = snapshot.posterURL(item), let image = UIImage(contentsOfFile: url.path) {
            Image(uiImage: image).resizable().scaledToFill()
        } else {
            ZStack { forest2; Image(systemName: "film").foregroundStyle(brass.opacity(0.6)) }
        }
    }
}

/// How many downloads are ready, and how far along the ones downloading are.
struct DownloadsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "Downloads", provider: SnapshotProvider()) { entry in
            DownloadsWidgetView(snapshot: entry.snapshot)
                .containerBackground(forest, for: .widget)
                .widgetURL(URL(string: "siphon://downloads"))
        }
        .configurationDisplayName("Downloads")
        .description("What's ready to watch offline and what's still downloading.")
        .supportedFamilies([.systemSmall, .accessoryCircular, .accessoryRectangular])
    }
}

struct DownloadsWidgetView: View {
    var snapshot: WidgetSnapshot
    @Environment(\.widgetFamily) private var family

    var body: some View {
        switch family {
        case .accessoryCircular:
            if let f = snapshot.downloadingFraction {
                Gauge(value: f) { Image(systemName: "arrow.down") } currentValueLabel: { Text("\(Int(f * 100))") }
                    .gaugeStyle(.accessoryCircularCapacity)
            } else {
                ZStack {
                    AccessoryWidgetBackground()
                    VStack(spacing: 0) {
                        Image(systemName: "drop.fill").font(.caption)
                        Text("\(snapshot.readyCount)").font(.headline)
                    }
                }
            }
        case .accessoryRectangular:
            VStack(alignment: .leading, spacing: 2) {
                Label("Siphon", systemImage: "drop.fill").font(.caption.weight(.semibold))
                Text("\(snapshot.readyCount) ready to watch")
                if let f = snapshot.downloadingFraction {
                    ProgressView(value: f) { Text("\(snapshot.downloadingCount) downloading").font(.caption2) }
                }
            }
        default:
            VStack(alignment: .leading, spacing: 8) {
                Image(systemName: snapshot.downloadingFraction == nil ? "drop.fill" : "drop").font(.title2).foregroundStyle(brass)
                Spacer()
                Text("\(snapshot.readyCount)").font(.system(size: 34, weight: .bold, design: .rounded)).foregroundStyle(cream)
                Text("ready to watch").font(.caption).foregroundStyle(cream.opacity(0.75))
                if let f = snapshot.downloadingFraction {
                    ProgressView(value: f).tint(brass)
                    Text("\(snapshot.downloadingCount) downloading · \(Int(f * 100)) %").font(.caption2).foregroundStyle(cream.opacity(0.7))
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        }
    }
}
