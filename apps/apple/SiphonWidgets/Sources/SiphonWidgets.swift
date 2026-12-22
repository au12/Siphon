import ActivityKit
import SwiftUI
import WidgetKit

@main
struct SiphonWidgets: WidgetBundle {
    var body: some Widget {
        DownloadLiveActivity()
        KeepWatchingWidget()
        DownloadsWidget()
    }
}

/// Download progress on the Lock Screen and in the Dynamic Island.
struct DownloadLiveActivity: Widget {
    private let brass = Color(red: 0.89, green: 0.71, blue: 0.36)
    private let forest = Color(red: 0.05, green: 0.10, blue: 0.08)
    private let cream = Color(red: 0.96, green: 0.94, blue: 0.88)

    var body: some WidgetConfiguration {
        ActivityConfiguration(for: DownloadActivityAttributes.self) { context in
            HStack(spacing: 14) {
                drop(done: context.state.done).frame(width: 34, height: 34)
                VStack(alignment: .leading, spacing: 5) {
                    Text(context.state.title).font(.headline).foregroundStyle(cream).lineLimit(1)
                    if context.state.fraction >= 0 && !context.state.done {
                        ProgressView(value: min(1, context.state.fraction)).tint(brass)
                    }
                    Text(context.state.detail).font(.caption).foregroundStyle(cream.opacity(0.75)).lineLimit(1)
                }
            }
            .padding(16)
            .activityBackgroundTint(forest)
            .activitySystemActionForegroundColor(brass)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    drop(done: context.state.done).frame(width: 30, height: 30).padding(.leading, 4)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    if context.state.fraction >= 0 {
                        Text("\(Int(min(1, context.state.fraction) * 100)) %").font(.headline.monospacedDigit()).foregroundStyle(brass)
                    }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(context.state.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                        if context.state.fraction >= 0 && !context.state.done { ProgressView(value: min(1, context.state.fraction)).tint(brass) }
                        Text(context.state.detail).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
            } compactLeading: {
                drop(done: context.state.done).frame(width: 18, height: 18)
            } compactTrailing: {
                if context.state.done {
                    Image(systemName: "checkmark").foregroundStyle(brass)
                } else if context.state.fraction >= 0 {
                    Text("\(Int(min(1, context.state.fraction) * 100))%").font(.caption2.monospacedDigit()).foregroundStyle(brass)
                } else {
                    Text("\(context.state.count)").font(.caption2).foregroundStyle(brass)
                }
            } minimal: {
                drop(done: context.state.done).frame(width: 16, height: 16)
            }
            .keylineTint(brass)
        }
    }

    /// The brand's drop, filled when everything is done.
    private func drop(done: Bool) -> some View {
        Image(systemName: done ? "drop.fill" : "drop").resizable().scaledToFit().foregroundStyle(brass)
    }
}
