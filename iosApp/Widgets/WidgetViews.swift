import SwiftUI
import WidgetKit

private struct WidgetPalette {
    let dark: Bool
    init(_ appearance: String, _ scheme: ColorScheme) {
        dark = appearance == "dark" || (appearance != "light" && scheme == .dark)
    }
    private func color(_ light: Int, _ night: Int) -> Color {
        let value = dark ? night : light
        return Color(red: Double(value >> 16) / 255, green: Double((value >> 8) & 255) / 255, blue: Double(value & 255) / 255)
    }
    var sheet: Color { color(0xFFFFFF, 0x1D1E22) }
    var ink: Color { color(0x16181D, 0xEDEBE6) }
    var muted: Color { color(0x474C59, 0xA4A7AF) }
    var line: Color { color(0xE4E0D9, 0x33353B) }
    var tray: Color { color(0xECE9E2, 0x26272C) }
    var blue: Color { color(0x2740E8, 0x8C9BFF) }
    var wash: Color { color(0xE6E9FD, 0x23284A) }
    func tracker(_ name: String) -> Color {
        switch name {
        // DESIGN Tracker palette, light / dark (same values as Color.tracker in the app).
        case "rose": color(0xB0577F, 0xE7A3C2)
        case "purple", "plum": color(0x7A4FB5, 0xC3A2F2)
        case "teal": color(0x1F7A86, 0x6CC7D3)
        case "moss": color(0x2A7353, 0x6BC69B)
        case "olive": color(0x6E7A2A, 0xB9C66A)
        case "slate": color(0x4F5868, 0xA4ADBD)
        default: blue
        }
    }
}

private extension Font {
    static func widgetText(_ size: CGFloat = 14, bold: Bool = false) -> Font {
        .custom(bold ? "AtkinsonHyperlegibleNext-Regular_SemiBold" : "AtkinsonHyperlegibleNext-Regular",
                size: size, relativeTo: size < 14 ? .caption : .body)
    }
    static func widgetNumber(_ size: CGFloat) -> Font {
        .custom("BricolageGrotesque-96ptExtraBold_SemiBold", size: size, relativeTo: .title)
    }
}

struct TodayWidgetView: View {
    let entry: TodayEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var scheme
    private var colors: WidgetPalette { WidgetPalette(entry.day.appearance, scheme) }
    private var captureURL: URL? { URL(string: "daylight://capture") }
    var body: some View {
        Group {
            switch family {
            case .accessoryRectangular:
                lockScreen.widgetURL(entry.day.items.first.flatMap { URL(string: "daylight://task/" + $0.taskID) } ?? captureURL)
            case .systemMedium:
                medium.widgetURL(captureURL)
            default:
                small.widgetURL(captureURL)
            }
        }
        .containerBackground(for: .widget) { colors.sheet }
    }

    private var small: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text("Today").font(.widgetText(13, bold: true))
                Spacer(minLength: 0)
                if entry.day.privateCount > 0 {
                    Text("\(entry.day.privateCount) private").font(.widgetText(11))
                }
            }
            Spacer(minLength: 0)
            HStack(alignment: .firstTextBaseline, spacing: 5) {
                Text("\(entry.day.remaining)").font(.widgetNumber(36)).foregroundStyle(colors.ink).contentTransition(.numericText())
                Text("left").font(.widgetText(15))
            }
            Spacer(minLength: 0)
            // Nothing planned has no share that is done.
            if entry.day.total > 0 {
                GeometryReader { g in
                    Capsule().fill(colors.tray)
                        .overlay(alignment: .leading) {
                            Capsule().fill(colors.blue).frame(width: g.size.width * entry.day.fraction).widgetAccentable()
                        }
                }.frame(height: 6).accessibilityHidden(true)
                Text("\(entry.day.completed) of \(entry.day.total) done").font(.widgetText(12, bold: true))
            }
        }
        .foregroundStyle(colors.muted).minimumScaleFactor(0.7).lineLimit(1)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    private var medium: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 6) {
                Text("Today").foregroundStyle(colors.ink)
                Text("·")
                Text(entry.date, format: .dateTime.weekday(.abbreviated).day().month(.abbreviated))
                Spacer(minLength: 2)
                if entry.day.privateCount > 0 { Text("\(entry.day.privateCount) private") }
            }.font(.widgetText(13, bold: true)).foregroundStyle(colors.muted).padding(.bottom, 3)
            if entry.day.items.isEmpty {
                Spacer()
                Text(entry.day.privateCount > 0 ? "Open Daylight to unlock" : "A clear day")
                    .font(.widgetText(16, bold: true)).foregroundStyle(colors.ink)
                Spacer()
            }
            ForEach(entry.day.items) { item in
                if item.id != entry.day.items.first?.id { Divider().overlay(colors.line) }
                HStack(spacing: 4) {
                    if item.waiting {
                        Link(destination: URL(string: "daylight://task/" + item.taskID)!) {
                            Image(systemName: "link").font(.system(size: 13)).foregroundStyle(colors.muted)
                                .frame(width: 24).frame(maxHeight: .infinity).contentShape(Rectangle())
                        }.accessibilityLabel("Open \(item.title), waiting on another task")
                    } else {
                        Button(intent: CompleteWidgetItem(item: item)) {
                            Image(systemName: "circle").font(.system(size: 17, weight: .light))
                                .frame(width: 24).frame(maxHeight: .infinity).contentShape(Rectangle())
                        }.buttonStyle(.plain).accessibilityLabel("Complete \(item.title)")
                    }
                    Link(destination: URL(string: "daylight://task/" + item.taskID)!) {
                        HStack {
                            Text(item.title).font(.widgetText(15))
                            Spacer(minLength: 4)
                            Text(item.time).font(.widgetText(13, bold: true)).foregroundStyle(colors.muted)
                        }.frame(maxHeight: .infinity).contentShape(Rectangle())
                    }
                }.foregroundStyle(colors.ink)
            }
            if entry.day.items.count < 3 { Spacer(minLength: 0) }
            HStack {
                Spacer()
                Link(destination: captureURL!) {
                    Text("+ Capture").font(.widgetText(13, bold: true)).foregroundStyle(colors.blue)
                        .padding(.horizontal, 14).padding(.vertical, 5).background(colors.wash, in: Capsule())
                }
            }.padding(.top, 3)
        }.lineLimit(1).minimumScaleFactor(0.75)
    }
    private var lockScreen: some View {
        VStack(alignment: .leading, spacing: 3) {
            if let next = entry.day.items.first {
                Text("Next: \(next.title)").font(.headline).lineLimit(1)
                Label(next.time + (next.minutes > 0 ? " · \(next.minutes)m" : ""), systemImage: "calendar")
                    .font(.caption.bold()).lineLimit(1)
            } else {
                Text("Today").font(.headline)
                Text(entry.day.privateCount > 0 ? "\(entry.day.privateCount) private" : "A clear day").font(.caption)
            }
        }.frame(maxWidth: .infinity, alignment: .leading).minimumScaleFactor(0.75)
    }
}

struct TrackerWidgetView: View {
    let entry: TrackerEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var scheme
    private var colors: WidgetPalette { WidgetPalette(entry.appearance, scheme) }
    private var circular: Bool { family == .accessoryCircular }
    var body: some View {
        Group {
            if let tracker = entry.tracker {
                if tracker.quick {
                    Button(intent: LogWidgetTracker(id: tracker.id)) { content(tracker) }
                        .buttonStyle(.plain).accessibilityLabel("Log \(tracker.title), \(tracker.label)")
                } else {
                    content(tracker).widgetURL(URL(string: "daylight://log/" + tracker.id))
                        .accessibilityLabel("Log \(tracker.title), \(tracker.label)")
                }
            } else {
                VStack(spacing: 6) {
                    Image(systemName: "chart.xyaxis.line").font(.title2)
                    if !circular { Text("Choose a tracker").font(.widgetText(14, bold: true)).multilineTextAlignment(.center) }
                }.widgetURL(URL(string: "daylight://today"))
            }
        }.containerBackground(for: .widget) { colors.sheet }
    }
    private func content(_ tracker: PublicTracker) -> some View {
        VStack(spacing: circular ? 2 : 8) {
            ZStack {
                Circle().stroke(circular ? Color.primary.opacity(0.2) : colors.tray, lineWidth: circular ? 4 : 8)
                Circle().trim(from: 0, to: tracker.fraction)
                    .stroke(circular ? Color.primary : colors.tracker(tracker.color),
                            style: StrokeStyle(lineWidth: circular ? 4 : 8, lineCap: .round))
                    .rotationEffect(.degrees(-90)).widgetAccentable()
                Text(tracker.label).font(circular ? .caption2.bold() : .widgetNumber(22))
                    .foregroundStyle(circular ? Color.primary : colors.ink).padding(4)
                    .minimumScaleFactor(0.45).lineLimit(1).contentTransition(.numericText())
            }.aspectRatio(1, contentMode: .fit).padding(circular ? 2 : 5)
            Text(tracker.title).font(circular ? .caption2 : .widgetText(15, bold: true))
                .foregroundStyle(circular ? Color.primary : colors.ink).lineLimit(1).minimumScaleFactor(0.65)
        }.frame(maxWidth: .infinity, maxHeight: .infinity).contentShape(Rectangle())
    }
}
