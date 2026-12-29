import SwiftUI

struct TaskReminders: View {
    @Environment(Planner.self) var model
    let item: Item
    @State private var editing: TaskReminder?
    private var regular: [TaskReminder] { item.alerts.filter { $0.kind == "normal" } }
    private var beyond: [String] { model.reminders.silent(item.id) }
    var body: some View {
        // With notifications off nothing is scheduled, so coverage would contradict the "Enable notifications" note below.
        if !beyond.isEmpty && !model.reminders.unavailable {
            CoverageCard(title: "Some alerts can’t be scheduled yet", message: "Daylight keeps the next 60. Open Daylight regularly to refresh.") {
                Button(model.reminders.report.coverageLabel ?? "View coverage") { model.path.append(.notifications) }
                    .font(.bodyText(14, bold: true)).multilineTextAlignment(.leading)
            }
        }
        VStack(alignment: .leading, spacing: 8) {
            Text("Alerts").sectionLabel()
            VStack(spacing: 0) {
                ForEach(regular) { alert in
                    Button { editing = alert } label: {
                        HStack(spacing: 8) {
                            Image(systemName: "bell").foregroundStyle(Color.muted)
                            Text(alert.label(model.state.settings.timeFormat)).foregroundStyle(Color.ink).multilineTextAlignment(.leading)
                            Spacer(minLength: 0)
                            if beyond.contains(alert.id) || !model.reminders.ringing.contains(item.id + "/" + alert.id) && model.reminders.failed.contains(where: { $0.hasSuffix("/" + alert.id) }) {
                                Text("Not yet scheduled").font(.bodyText(12, bold: true)).foregroundStyle(Color.plum)
                                    .padding(.horizontal, 9).padding(.vertical, 4).background(Color.plum.opacity(0.1), in: Capsule())
                            }
                        }.padding(.horizontal, 16).frame(minHeight: 50).contentShape(Rectangle())
                    }.disabled(model.isArchived)
                    Divider()
                }
                if !model.isArchived {
                    Button { editing = TaskReminder() } label: {
                        Label("Add alert", systemImage: "plus").font(.bodyText(16, bold: true))
                            .padding(.horizontal, 16).frame(maxWidth: .infinity, minHeight: 50, alignment: .leading)
                    }
                }
            }.surface()
            if !item.alerts.isEmpty && model.reminders.unavailable {
                Button { model.reminders.enable() } label: {
                    Label("Alerts saved · Enable notifications for delivery", systemImage: "bell.slash")
                        .font(.bodyText(14)).multilineTextAlignment(.leading).frame(minHeight: 44)
                }
            }
        }.sheet(item: $editing) { value in
            ReminderEditor(item: item, original: value).presentationBackground(Color.paper)
                .font(.bodyText()).tint(.blueInk).errorAlert(model, active: true)
        }
    }
}

struct ReadySwitch: View {
    @Environment(Planner.self) var model
    let item: Item
    var body: some View {
        Toggle(isOn: Binding(get: { item.readyToStart }, set: { on in
            model.send("setReady", ["id": item.id, "enabled": on])
        })) {
            VStack(alignment: .leading, spacing: 3) {
                Label("Ready to start", systemImage: "bell")
                Text("Notify me when the last prerequisite is done.").font(.bodyText(14)).foregroundStyle(Color.muted)
            }
        }.padding(14).surface().tint(Color.blueInk).disabled(model.isArchived)
    }
}

struct ReminderEditor: View {
    @Environment(Planner.self) var model
    @Environment(\.dismiss) var dismiss
    let item: Item
    let original: TaskReminder
    @State private var anchor = "none"
    @State private var mode = "at"
    @State private var minutes = 10
    @State private var days = 0
    @State private var moment = Date.distantPast
    @State private var first: [AnyHashable]?
    private var fields: [AnyHashable] { [anchor, mode, minutes, days, moment] }
    private var owner: Item {
        var root = item
        while root.repeatRule == nil, let parent = root.parentId.flatMap(model.state.item) { root = parent }
        return root.repeatRule == nil ? item : root
    }
    private var relativeOnly: Bool { owner.id != item.id }
    /// 04: recurring tasks (and steps of a recurring parent) don't offer standalone reminders;
    /// a specific time becomes an occurrence-start alert instead.
    private var recurring: Bool { owner.repeatRule != nil }
    private var dateOnly: Bool {
        if anchor == "deadline" { return owner.deadline?.time == nil }
        if anchor == "occurrence" { return owner.repeatRule?.times.isEmpty == true }
        return owner.blocks.first { $0.id == anchor }?.time == nil
    }
    var body: some View {
        EditorForm(title: original.id.isEmpty ? "Add alert" : "Edit alert",
                   enabled: anchor != "none" || moment > model.now, save: save,
                   changed: first != nil && fields != first, isPrivate: !model.state.isPublic([item.id])) {
            Section("Remind me") {
                Picker("Relative to", selection: $anchor) {
                    if !recurring { Text("Specific date and time").tag("none") }
                    if owner.deadline != nil { Text("Deadline").tag("deadline") }
                    if owner.repeatRule != nil { Text("Occurrence start").tag("occurrence") }
                    ForEach(owner.blocks) { block in
                        Text("Block · " + block.start.label(model.now, model.state.settings.timeFormat)).tag(block.id)
                    }
                }
                if anchor == "none" {
                    DatePicker("When", selection: $moment, in: model.now...)
                } else {
                    if !dateOnly {
                        Picker("When", selection: $mode) {
                            Text("At time").tag("at"); Text("Before").tag("before")
                            Text("After").tag("after"); Text("Day and time").tag("day")
                        }
                    }
                    if dateOnly || mode == "day" {
                        Stepper(days == 0 ? "On the day" : days == 1 ? "1 day before" : "\(days) days before", value: $days, in: 0...3650)
                        DatePicker("Time", selection: $moment, displayedComponents: .hourAndMinute)
                    } else if mode != "at" {
                        HStack {
                            TextField("Minutes", value: $minutes, format: .number).numberKeys(decimal: false)
                            Text("minutes").foregroundStyle(Color.muted)
                            Stepper("Minutes", value: $minutes, in: 1...525600).labelsHidden()
                        }
                    }
                }
            }
            if relativeOnly {
                Text("This step’s reminder follows each occurrence of its parent.").font(.bodyText(14))
            } else if recurring {
                Text("Alerts on a repeating task follow each occurrence.").font(.bodyText(14))
            }
            if !original.id.isEmpty {
                Button("Delete alert", role: .destructive) {
                    if model.send("deleteAlert", ["id": item.id, "alertId": original.id], toast: "Alert deleted") { dismiss() }
                }
            }
        }.onAppear {
            let new = original.id.isEmpty
            anchor = new ? (owner.deadline != nil ? "deadline" : owner.blocks.first?.id ??
                (owner.repeatRule == nil ? "none" : "occurrence")) : original.blockId ?? original.anchor
            // An older standalone reminder on a recurring task is edited as an occurrence-start alert.
            let standalone = anchor == "none" && recurring
            if standalone { anchor = "occurrence" }
            days = original.daysBefore
            minutes = original.offsetMin == 0 ? 10 : abs(original.offsetMin)
            mode = days > 0 || original.time != nil ? "day" : original.offsetMin < 0 ? "before" : original.offsetMin > 0 ? "after" : "at"
            if let ms = original.epochMillis, standalone {
                moment = Date(timeIntervalSince1970: Double(ms) / 1000)
                mode = "day"
            } else if let ms = original.epochMillis { moment = Date(timeIntervalSince1970: Double(ms) / 1000) }
            else if anchor == "none" { moment = model.now.addingTimeInterval(3600) }
            else { moment = Dates.format("HH:mm").date(from: original.time ?? "09:00") ?? model.now }
            first = fields
        }.onChange(of: anchor) { _, value in
            if value == "none" && moment <= model.now { moment = model.now.addingTimeInterval(3600) }
        }
    }
    private func save() -> Bool {
        var alert = TaskReminder(id: original.id, anchor: anchor)
        if anchor == "none" {
            alert.epochMillis = Int64(moment.timeIntervalSince1970 * 1000)
            alert.zone = TimeZone.autoupdatingCurrent.identifier
        } else {
            if anchor != "occurrence" && anchor != "deadline" {
                alert.anchor = "block"; alert.blockId = anchor
            }
            if dateOnly || mode == "day" {
                alert.daysBefore = days
                alert.time = Dates.format("HH:mm").string(from: moment)
            } else if mode != "at" {
                guard (1...525600).contains(minutes) else { model.error = "Enter 1 to 525600 minutes."; return false }
                alert.offsetMin = mode == "before" ? -minutes : minutes
            }
        }
        return model.send("saveAlert", ["id": item.id, "alert": alert.payload], toast: "Alert saved")
    }
}
