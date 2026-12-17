import SwiftUI
import UserNotifications

struct NotificationPrimer: View {
    @Environment(Planner.self) var model
    var body: some View {
        ScrollView {
            VStack(spacing: 20) {
                VStack(spacing: 24) {
                    ForEach(0..<3, id: \.self) { _ in Image(systemName: "bell").font(.bodyText(14)) }
                }
                .frame(width: 54, height: 136)
                .background(LinearGradient(colors: [.wash, .sheet, .plum.opacity(0.15)], startPoint: .top, endPoint: .bottom), in: Capsule())
                .overlay(Capsule().stroke(Color.line))
                .overlay(Capsule().fill(Color.blueInk).frame(width: 78, height: 3).offset(y: -10))
                .accessibilityHidden(true)
                Text("Let Daylight tap you on the shoulder").font(.head(26)).multilineTextAlignment(.center)
                    .accessibilityAddTraits(.isHeader)
                Text("Alerts are scheduled on this iPhone, so they arrive even offline or with the app closed. We’ll only notify you for times you set.")
                    .foregroundStyle(Color.muted).multilineTextAlignment(.center)
                VStack(alignment: .leading, spacing: 12) {
                    feature("bell", "Works offline", .muted)
                    feature("repeat", "Repeats handled for you", .plum)
                    feature("checkmark.circle", "Complete or snooze from the alert", .moss)
                }.frame(maxWidth: .infinity, alignment: .leading)
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Image(systemName: "sunrise").foregroundStyle(.white).padding(4).background(Color.action, in: RoundedRectangle(cornerRadius: 4))
                        Text("Daylight").font(.bodyText(13, bold: true))
                        Spacer()
                        Text("now").font(.bodyText(12))
                    }.foregroundStyle(Color.muted)
                    Text("Water plants · " + "07:30".reminderTime(model.state.settings.timeFormat)).font(.bodyText(17, bold: true))
                    Text("Starts in 10 min").font(.bodyText(14)).foregroundStyle(Color.muted)
                    HStack { Text("Complete").chip(); Text("Snooze 10 min").chip() }.padding(.top, 5)
                }.padding(14).surface().accessibilityElement(children: .combine).accessibilityLabel("Example reminder. Water plants at " + "07:30".reminderTime(model.state.settings.timeFormat) + ". Complete or snooze for ten minutes.")
                Button { model.reminders.permissionChoice(true) } label: {
                    Text("Continue").font(.bodyText(16, bold: true)).foregroundStyle(.white)
                        .frame(maxWidth: .infinity, minHeight: 50).background(Color.action, in: Capsule())
                }
                Button("Not now") { model.reminders.permissionChoice(false) }.frame(minHeight: 44).foregroundStyle(Color.ink)
                Text("If you say no, your alerts stay saved and you can turn them on later.")
                    .font(.bodyText(14)).foregroundStyle(Color.muted).multilineTextAlignment(.center)
            }.padding(21).padding(.top, 14)
        }
        .background(Color.paper).presentationBackground(Color.paper).presentationDragIndicator(.visible)
        .font(.bodyText()).foregroundStyle(Color.ink)
    }
    private func feature(_ icon: String, _ label: LocalizedStringKey, _ color: Color) -> some View {
        HStack(spacing: 12) { Image(systemName: icon).frame(width: 20).foregroundStyle(color); Text(label) }
    }
}

struct NotificationSummary: View {
    @Environment(Planner.self) var model
    var body: some View {
        let service = model.reminders
        if service.unavailable {
            // Without permission nothing reaches this iPhone, so coverage and budget would only contradict "Off".
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Circle().fill(Color.signal).frame(width: 9, height: 9)
                    Text("Notifications are off").font(.bodyText(17, bold: true))
                    Image(systemName: "bell.slash").foregroundStyle(Color.muted)
                    Spacer()
                }
                Text("Your alerts are saved. Turn on notifications to receive them on this iPhone.")
                    .font(.bodyText(14)).foregroundStyle(Color.muted).fixedSize(horizontal: false, vertical: true)
                Button { service.enable() } label: {
                    Text("Turn on").font(.bodyText(16, bold: true)).foregroundStyle(.white)
                        .frame(maxWidth: .infinity, minHeight: 44).background(Color.action, in: Capsule())
                }.accessibilityHint(service.permission == .denied ? "Opens Settings" : "Asks for permission")
                Divider()
                Button { model.path.append(.notifications) } label: {
                    HStack { Text("Default alerts"); Spacer(); Image(systemName: "chevron.right").foregroundStyle(Color.muted) }
                        .frame(minHeight: 32).contentShape(Rectangle())
                }.foregroundStyle(Color.ink)
            }.padding(16).multilineTextAlignment(.leading)
        } else {
            Button { model.path.append(.notifications) } label: {
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Circle().fill(Color.moss).frame(width: 9, height: 9)
                        Text(service.status).font(.bodyText(17, bold: true))
                        Image(systemName: "bell.badge").foregroundStyle(Color.moss)
                        Spacer()
                        Text(service.timeSensitive ? "Time Sensitive: On" : "Time Sensitive: Off").font(.bodyText(14)).foregroundStyle(Color.muted)
                    }
                    Divider()
                    Label {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(service.report.coverageLabel ?? "Alert coverage").font(.bodyText(16, bold: true))
                            Text("\(service.report.scheduled + service.report.reserved) of 60 used · 4 kept free · refills when you open Daylight")
                                .font(.bodyText(14)).foregroundStyle(Color.muted)
                        }
                    } icon: { Image(systemName: "clock").foregroundStyle(Color.muted) }
                    HStack(spacing: 4) {
                        ProgressView(value: Double(min(service.report.scheduled + service.report.reserved, 60)), total: 60).tint(Color.blueInk)
                        ForEach(0..<4, id: \.self) { _ in Circle().stroke(Color.blueInk.opacity(0.65)).frame(width: 5, height: 5) }
                    }
                    if !service.report.beyond.isEmpty {
                        Label("Some alerts fall after this date. Open Daylight regularly to refresh.", systemImage: "exclamationmark.triangle")
                            .font(.bodyText(14)).foregroundStyle(Color.signal).padding(10).background(Color.signal.opacity(0.09), in: RoundedRectangle(cornerRadius: 9))
                    }
                    Divider()
                    HStack { Text("Default alerts"); Spacer(); Image(systemName: "chevron.right").foregroundStyle(Color.muted) }
                }.padding(16).multilineTextAlignment(.leading).contentShape(Rectangle())
            }.foregroundStyle(Color.ink)
        }
    }
}

struct NotificationSettings: View {
    @Environment(Planner.self) var model
    @State private var showBeyond = false
    @State private var showActions = false
    private var service: ReminderService { model.reminders }
    private var defaults: DefaultReminders { model.state.settings.alertDefaults }
    private func save<T>(_ key: WritableKeyPath<DefaultReminders, T>, _ value: T) {
        var d = defaults
        d[keyPath: key] = value
        model.send("alertDefaults", d.command)
    }
    private func binding<T>(_ key: WritableKeyPath<DefaultReminders, T>) -> Binding<T> {
        Binding(get: { defaults[keyPath: key] }, set: { save(key, $0) })
    }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 21) {
                PageHeader(back: "Settings", title: "Notifications")
                status
                if !service.unavailable, let headline = service.report.coverageLabel {
                    CoverageCard(title: headline, message: service.report.beyond.isEmpty ? "Open Daylight regularly to refresh." :
                        (service.report.beyond.count == 1 ? "One item has" : "\(service.report.beyond.count) items have") + " alerts after this date. Open Daylight regularly to refresh.") {
                        if !service.report.beyond.isEmpty {
                            Button { showBeyond.toggle() } label: { Label("View items", systemImage: "chevron.right").font(.bodyText(14, bold: true)) }
                            if showBeyond {
                                ForEach(service.report.beyond.keys.sorted(), id: \.self) { id in
                                    if let item = model.state.item(id) {
                                        Button(item.title) { model.path.append(.item(id)) }.frame(minHeight: 44)
                                    } else if let tracker = model.state.tracking.item(id), !tracker.locked {
                                        Button(tracker.name) { model.path.append(.tracker(id)) }.frame(minHeight:44)
                                    }
                                }
                                if !model.state.unlocked && service.report.beyond.keys.contains(where: { model.state.item($0) == nil && model.state.tracking.item($0)?.locked != false }) {
                                    Button("Unlock Private") { Task { await model.unlock() } }.frame(minHeight: 44)
                                }
                            }
                        }
                    }
                }
                group("Default alerts", footer: "Applies to new items.") {
                    offset("Deadline", \.timedMin, "At time")
                    Divider()
                    day("Date-only deadline", \.dateTime)
                    Divider()
                    offset("Work block", \.blockMin, "At start")
                    Divider()
                    day("All-day work block", \.allDayTime)
                    Divider()
                    offset("Recurring time of day", \.recurringMin, "At time")
                }
                group("Quiet hours", footer: "Deadline alerts still break through when Time Sensitive is allowed.") {
                    Toggle("Quiet hours", isOn: binding(\.quiet)).frame(minHeight: 48)
                    if defaults.quiet {
                        Divider(); time("From", binding(\.quietFrom))
                        Divider(); time("To", binding(\.quietTo))
                    }
                    Divider()
                    Toggle("Time Sensitive deadlines", isOn: binding(\.urgent)).frame(minHeight: 48)
                }
                group("Actions") {
                    DisclosureGroup(isExpanded: $showActions) {
                        Text("Snooze one alert for 10 minutes or 1 hour. The task time stays the same.")
                            .font(.bodyText(14)).foregroundStyle(Color.muted).padding(.bottom, 12)
                    } label: { HStack { Text("Snooze options"); Spacer(); Text("10 min, 1 hour").foregroundStyle(Color.muted) }.frame(minHeight: 48) }
                    Divider()
                    Toggle("Banner while app is open", isOn: binding(\.banner)).frame(minHeight: 48)
                }
            }.padding(.horizontal, 20).padding(.bottom, 32)
        }.background(Color.paper).tint(Color.blueInk)
    }

    private var status: some View {
        VStack(alignment: .leading, spacing: 10) {
            Button { service.enable() } label: {
                Label(service.unavailable ? "Notifications off · Enable" :
                    service.timeSensitive ? "Notifications on · Time Sensitive allowed" : "Notifications on · Time Sensitive off",
                      systemImage: service.unavailable ? "bell.slash" : "checkmark.circle")
                    .font(.bodyText(14, bold: true)).foregroundStyle(service.unavailable ? Color.blueInk : Color.moss)
                    .multilineTextAlignment(.leading).frame(minHeight: 32)
            }
            if !service.unavailable {
                HStack(alignment: .firstTextBaseline) {
                    Text("\(service.report.scheduled) of 60").font(.head(25))
                    Text("Alerts scheduled").foregroundStyle(Color.muted)
                }
                ProgressView(value: Double(min(service.report.scheduled, 60)), total: 60).tint(Color.ink)
                if service.report.reserved > 0 { Text("\(service.report.reserved) reserved for Ready to start").font(.bodyText(14)) }
                Text("4 slots kept free for snoozes and new alerts.").font(.bodyText(14)).foregroundStyle(Color.muted)
            } else { Text("Your alerts are saved. Allow notifications to receive them on this iPhone.").font(.bodyText(14)) }
            if !service.failed.isEmpty {
                Button("Some alerts couldn’t be scheduled. Retry") { service.requestRefresh() }.foregroundStyle(Color.signal)
            }
        }.padding(16).frame(maxWidth: .infinity, alignment: .leading).surface()
    }

    private func group<Content: View>(_ title: LocalizedStringKey, footer: LocalizedStringKey? = nil,
                                      @ViewBuilder _ content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(title).sectionLabel()
            VStack(spacing: 0) { content() }.padding(.horizontal, 16).surface()
            if let footer { Text(footer).font(.bodyText(14)).foregroundStyle(Color.muted) }
        }
    }

    private func offset(_ label: LocalizedStringKey, _ key: WritableKeyPath<DefaultReminders, Int?>, _ zero: String) -> some View {
        let value = defaults[keyPath: key]
        return Menu {
            Button("Off") { save(key, nil) }
            Button(zero) { save(key, 0) }
            ForEach([5, 10, 15, 30, 60, 120], id: \.self) { minutes in
                Button("\(minutes.reminderInterval) before") { save(key, -minutes) }
            }
        } label: {
            HStack {
                Text(label).foregroundStyle(Color.ink)
                Spacer()
                Text(value.map { $0 == 0 ? zero : "\(abs($0).reminderInterval) before" } ?? "Off").foregroundStyle(Color.muted)
                Image(systemName: "chevron.right").font(.caption).foregroundStyle(Color.muted)
            }.frame(minHeight: 48)
        }
    }
    private func day(_ label: LocalizedStringKey, _ key: WritableKeyPath<DefaultReminders, String?>) -> some View {
        HStack {
            if defaults[keyPath: key] != nil {
                time(label, Binding(get: { defaults[keyPath: key] ?? "09:00" }, set: { save(key, $0) }))
                Button { save(key, nil) } label: { Image(systemName: "minus.circle").frame(width: 38, height: 44) }
                    .accessibilityLabel("Disable default alert")
            } else {
                Button { save(key, "09:00") } label: { HStack { Text(label); Spacer(); Text("Off") }.frame(minHeight: 48) }
            }
        }
    }
    private func time(_ label: LocalizedStringKey, _ value: Binding<String>) -> some View {
        DatePicker(label, selection: Binding(get: { Dates.format("HH:mm").date(from: value.wrappedValue) ?? model.now },
            set: { value.wrappedValue = Dates.format("HH:mm").string(from: $0) }), displayedComponents: .hourAndMinute)
            .frame(minHeight: 48)
    }
}

struct CoverageCard<Content: View>: View {
    let title, message: String
    @ViewBuilder var content: () -> Content
    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: "clock").foregroundStyle(Color.plum)
            VStack(alignment: .leading, spacing: 6) {
                Text(title).font(.bodyText(16, bold: true))
                Text(message).font(.bodyText(15)).foregroundStyle(Color.muted)
                content()
            }
        }.padding(16).frame(maxWidth: .infinity, alignment: .leading).surface()
            .overlay(alignment: .leading) { Rectangle().fill(Color.plum).frame(width: 3) }
            .clipShape(RoundedRectangle(cornerRadius: 12))
    }
}
