import AppIntents
import SwiftUI
import WidgetKit

@main
struct DaylightWidgets: WidgetBundle {
    var body: some Widget {
        TodayWidget()
        TrackerWidget()
        NowNextWidget()
        FocusLiveActivity()
        if #available(iOS 18.0, *) { CaptureControl() }
    }
}

struct TodayWidgetConfiguration: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Today"
    static let description = IntentDescription("Show today’s tasks and progress.")
}

struct TrackerWidgetConfiguration: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Tracker"
    static let description = IntentDescription("Choose a public tracker to show on your Home or Lock Screen.")
    @Parameter(title: "Tracker") var tracker: DaylightTrackerEntity?
}

struct TodayEntry: TimelineEntry, Sendable {
    let date: Date
    let day: SurfaceDay
    static var placeholder: Self {
        Self(date: .now, day: SurfaceDay(appearance: "system", items: [
            TodayItem(taskID: "sample-1", title: "Standup", time: "9 AM", occurrenceID: nil, minutes: 15),
            TodayItem(taskID: "sample-2", title: "Draft roadmap", time: "11 AM", occurrenceID: nil, minutes: 60),
            TodayItem(taskID: "sample-3", title: "Call dentist", time: "3:30 PM", occurrenceID: nil, minutes: 0)
        ], completed: 6, total: 10, remaining: 4, privateCount: 0))
    }
}

struct TrackerEntry: TimelineEntry, Sendable {
    let date: Date
    let tracker: PublicTracker?
    let appearance: String
    static var placeholder: Self {
        Self(date: .now, tracker: PublicTracker(id: "sample", title: "Water", value: 5, target: 8,
            color: "blue", quickField: "amount", isCount: true), appearance: "system")
    }
}

private func refreshDate(after date: Date) -> Date {
    let nextHour = date.addingTimeInterval(3600)
    let tomorrow = Calendar.autoupdatingCurrent.dateInterval(of: .day, for: date)?.end ?? nextHour
    return min(nextHour, tomorrow)
}

struct TodayProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> TodayEntry { .placeholder }
    func snapshot(for configuration: TodayWidgetConfiguration, in context: Context) async -> TodayEntry {
        if context.isPreview { return .placeholder }
        let now = Date.now
        return TodayEntry(date: now, day: (try? await SurfaceBridge.today(at: now)) ?? .empty)
    }
    func timeline(for configuration: TodayWidgetConfiguration, in context: Context) async -> Timeline<TodayEntry> {
        let entry = await snapshot(for: configuration, in: context)
        return Timeline(entries: [entry], policy: .after(refreshDate(after: entry.date)))
    }
}

struct TrackerProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> TrackerEntry { .placeholder }
    func snapshot(for configuration: TrackerWidgetConfiguration, in context: Context) async -> TrackerEntry {
        if context.isPreview { return .placeholder }
        // Never render the persisted entity's name. Its owner may have made the tracker private.
        let data = try? await SurfaceBridge.tracker(id: configuration.tracker?.id)
        return TrackerEntry(date: .now, tracker: data?.0, appearance: data?.1 ?? "system")
    }
    func timeline(for configuration: TrackerWidgetConfiguration, in context: Context) async -> Timeline<TrackerEntry> {
        let entry = await snapshot(for: configuration, in: context)
        return Timeline(entries: [entry], policy: .after(refreshDate(after: entry.date)))
    }
}

struct TodayWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: "Daylight.Today", intent: TodayWidgetConfiguration.self, provider: TodayProvider()) {
            TodayWidgetView(entry: $0)
        }
        .configurationDisplayName("Today")
        .description("See your progress, complete the next task or capture a new one.")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular])
    }
}
struct TrackerWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: "Daylight.Tracker", intent: TrackerWidgetConfiguration.self, provider: TrackerProvider()) {
            TrackerWidgetView(entry: $0)
        }
        .configurationDisplayName("Tracker")
        .description("See a goal ring and log an entry from your Home or Lock Screen.")
        .supportedFamilies([.systemSmall, .accessoryCircular])
    }
}

@available(iOS 18.0, *)
struct CaptureControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "Daylight.Capture") {
            ControlWidgetButton(action: OpenCaptureControl()) {
                Label("Quick capture", systemImage: "plus.circle.fill")
            }
        }
        .displayName("Quick capture")
        .description("Open a new task in Daylight.")
    }
}
