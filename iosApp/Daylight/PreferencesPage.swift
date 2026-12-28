import SwiftUI

/// Settings › Preferences: how the app opens, what Today shows first, the hours of a day, and what a swipe does.
/// Every choice is saved at once.
struct ArrangementScreen: View {
    @Environment(Planner.self) private var model
    private var prefs: AppPreferences { model.prefs }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                PageHeader(back: model.backTitle(.arrange), title: "Preferences")
                opening
                VStack(alignment: .leading, spacing: 8) {
                    group("Today", nil) { SectionOrder() }
                    if prefs.sections.map(\.id) != AppPreferences.usualSections {
                        Button("Usual order") { model.prefer("Usual order of Today", ["sections": NSNull()]) }.foregroundStyle(Color.blueInk).frame(minHeight: 44).padding(.horizontal, 4)
                    }
                }
                hours
                group("Daily routines", nil) {
                    routine("weekday", prefs.weekday)
                    Divider()
                    routine("weekend", prefs.weekend)
                }
                // Rows swipe only in Inbox on iPhone.
                group("Swipes in Inbox", "Everything a swipe does is also in the menu of a row. Touch and hold to open it.") {
                    SwipePreview(right: prefs.right, left: prefs.left)
                    Divider()
                    swipe("Swipe right", prefs.right, "swipeRight")
                    Divider()
                    swipe("Swipe left", prefs.left, "swipeLeft")
                }
            }.padding(.horizontal, 20).padding(.bottom, 32)
        }.foregroundStyle(Color.ink).background(Color.paper)
    }
    private var opening: some View {
        group("Opening and rows", "A reminder, a widget or a link still opens its own page.") {
            choice("Open Daylight on", prefs.openingTab, SectionTab.allCases.map { ($0.rawValue.lowercased(), $0.rawValue) }) { model.prefer("Opening tab saved", ["openingTab": $0]) }
            Divider()
            choice("Rows", prefs.density, [("comfortable", "Comfortable"), ("compact", "Compact")]) { model.prefer("Rows are " + $0, ["density": $0]) }
            Divider()
            Button { model.path = []; model.tab = .lists } label: {
                HStack(spacing: 8) { words("List icons and colours", "Under Edit list, in each list"); Spacer(minLength: 0); arrow("chevron.right") }.settingRow()
            }
        }
    }
    private var hours: some View {
        group("Hours", nil) {
            let work = model.state.settings.workHours
            toggle("Working hours", "Times are suggested only in these hours", work != nil) { saveWork($0 ? "09:00" : nil, $0 ? "18:00" : nil) }
            if let work {
                HourRows(first: "Start", last: "End", start: work.start, end: work.end,
                         problem: { $0 < $1 ? nil : "Choose an end time after the start time." }, save: { saveWork($0, $1) })
            }
            Divider()
            toggle("Sleeping hours", "The timeline shows the hours you are up", prefs.sleepHours != nil) {
                if $0 { saveSleep("23:00", "07:00") } else { model.prefer("Sleeping hours off", ["sleepHours": NSNull()]) }
            }
            if let sleep = prefs.sleepHours {
                HourRows(first: "Go to sleep", last: "Get up", start: sleep.start, end: sleep.end,
                         problem: { $0 == $1 ? "Choose two different times." : nil }, save: saveSleep)
            }
        }
    }
    private func saveWork(_ start: String?, _ end: String?) {
        _ = model.save(start == nil ? "Working hours off" : "Working hours saved") { $0.saveWorkHours(start: start, end: end) }
    }
    private func saveSleep(_ start: String, _ end: String) { model.prefer("Sleeping hours saved", ["sleepHours": ["start": start, "end": end]]) }
    @ViewBuilder private func routine(_ day: String, _ routine: AppPreferences.Daily) -> some View {
        toggle(day.capitalized + " mornings", "Choose up to three tasks for the day", routine.morning) { model.setRoutine(\.morning, $0, days: [day]) }
        Divider()
        toggle(day.capitalized + " evenings", "See what is left and move what you choose", routine.evening) { model.setRoutine(\.evening, $0, days: [day]) }
    }

    private func group<Rows: View>(_ title: String, _ hint: String?, @ViewBuilder _ rows: () -> Rows) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).sectionLabel().padding(.leading, 4)
            VStack(spacing: 0) { rows() }.surface()
            if let hint { Text(hint).font(.type(.bodySm)).foregroundStyle(Color.muted).padding(.horizontal, 4) }
        }
    }
    private func words(_ title: String, _ note: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).foregroundStyle(Color.ink)
            Text(note).font(.type(.bodySm)).foregroundStyle(Color.muted)
        }.multilineTextAlignment(.leading)
    }
    private func arrow(_ icon: String) -> some View { Image(systemName: icon).iconFont(12, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true) }
    private func toggle(_ title: String, _ note: String, _ on: Bool, _ set: @escaping (Bool) -> Void) -> some View {
        Toggle(isOn: Binding(get: { on }, set: set)) { words(title, note) }.tint(.action).padding(.horizontal, 16).padding(.vertical, 8).frame(minHeight: 48)
    }
    private func choice(_ title: String, _ value: String, _ choices: [(String, String)], _ set: @escaping (String) -> Void) -> some View {
        Menu {
            Picker(title, selection: Binding(get: { value }, set: set)) { ForEach(choices, id: \.0) { Text($0.1).tag($0.0) } }
        } label: {
            HStack(spacing: 8) {
                Text(title).foregroundStyle(Color.ink).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                Text(choices.first { $0.0 == value }?.1 ?? "").foregroundStyle(Color.muted).multilineTextAlignment(.trailing)
                arrow("chevron.up.chevron.down")
            }.settingRow()
        }
    }
    @ViewBuilder private func swipe(_ title: String, _ value: Swipe, _ field: String) -> some View {
        choice(title, value.rawValue, Swipe.allCases.map { ($0.rawValue, $0.name) }) { model.prefer(title + " saved", [field: $0]) }
        Text(value.note).font(.type(.bodySm)).foregroundStyle(Color.muted).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 16).padding(.bottom, 12)
    }
}
private extension View {
    func settingRow() -> some View { padding(.horizontal, 16).padding(.vertical, 8).frame(maxWidth: .infinity, minHeight: 48).contentShape(Rectangle()) }
}

/// Two times of day. The wheels turn through many; only the ones they stop at are saved.
private struct HourRows: View {
    @Environment(Planner.self) private var model
    let first, last, start, end: String
    let problem: (String, String) -> String?
    let save: (String, String) -> Void
    @State private var from = Date()
    @State private var to = Date()
    @State private var read = false
    var body: some View {
        VStack(spacing: 0) {
            Divider()
            picker(first, $from)
            Divider()
            picker(last, $to)
            if read, let words = problem(from.label("HH:mm"), to.label("HH:mm")) {
                Divider()
                Fact(icon: "exclamationmark.circle", text: words, tint: .signal).padding(16).frame(maxWidth: .infinity, alignment: .leading)
            }
        }.onChange(of: [start, end], initial: true) { from = time(start); to = time(end); read = true }
            .task(id: [from, to]) {
                guard changed else { return }
                do { try await _Concurrency.Task.sleep(for: .milliseconds(700)) } catch { return }
                keep()
            }.onDisappear(perform: keep)
    }
    private var changed: Bool { read && (from.label("HH:mm") != start || to.label("HH:mm") != end) }
    private func keep() {
        let new = (from.label("HH:mm"), to.label("HH:mm"))
        if changed, problem(new.0, new.1) == nil { save(new.0, new.1) }
    }
    private func time(_ clock: String) -> Date { Dates.format("yyyy-MM-dd HH:mm").date(from: Dates.day(model.now) + " " + clock.prefix(5)) ?? model.now }
    private func picker(_ name: String, _ value: Binding<Date>) -> some View {
        DatePicker(name, selection: value, displayedComponents: .hourAndMinute).clockFormat(model.state.settings.timeFormat)
            .padding(.horizontal, 16).padding(.vertical, 6).frame(minHeight: 48)
    }
}

/// A row between what shows when it is pulled aside.
private struct SwipePreview: View {
    @Environment(\.dynamicTypeSize) private var textSize
    let right, left: Swipe
    var body: some View {
        HStack(spacing: 0) {
            side(right)
            Text("Your task").foregroundStyle(Color.ink).lineLimit(1).minimumScaleFactor(0.6).padding(.horizontal, 14).frame(maxWidth: .infinity, alignment: .leading)
            side(left)
        }.frame(minHeight: 60).fixedSize(horizontal: false, vertical: true)
            .clipShape(UnevenRoundedRectangle(topLeadingRadius: 12, topTrailingRadius: 12)).accessibilityHidden(true)
    }
    @ViewBuilder private func side(_ what: Swipe) -> some View {
        if what != .none {
            VStack(spacing: 3) {
                Image(systemName: what.icon).iconFont(17)
                if !textSize.isAccessibilitySize { Text(what.name).font(.type(.labelMd)) }
            }.foregroundStyle(what == .file ? Color.white : .paper).padding(.horizontal, 12).padding(.vertical, 10).frame(minWidth: 74, maxHeight: .infinity).background(what.tint)
        }
    }
}

/// The order of Today and what is folded there.
private struct SectionOrder: View {
    @Environment(Planner.self) private var model
    @State private var over: String?
    var body: some View {
        let all = model.prefs.sections
        ForEach(all) { section in
            let name = AppPreferences.sectionNames[section.id] ?? section.id
            if section.id != all.first?.id { Divider() }
            HStack(spacing: 0) {
                state(section.id, name)
                step("Move \(name) up", "chevron.up", section.id, -1)
                step("Move \(name) down", "chevron.down", section.id, 1)
                // Screen readers use the buttons.
                Image(systemName: "line.3.horizontal").iconFont(14).foregroundStyle(Color.muted.opacity(0.7)).frame(width: 40, height: 48).contentShape(Rectangle())
                    .draggable("section:" + section.id) { Text(name).padding(12).background(Color.sheet, in: RoundedRectangle(cornerRadius: 12)) }
                    .accessibilityLabel("Drag \(name)")
            }.padding(.trailing, 4).background(over == section.id ? Color.wash : Color.clear)
                .dropDestination(for: String.self) { values, _ in
                    guard let raw = values.first, raw.hasPrefix("section:"), let to = place(section.id) else { return false }
                    return move(String(raw.dropFirst(8)), to)
                } isTargeted: { if $0 { over = section.id } else if over == section.id { over = nil } }
        }
    }
    private func place(_ id: String) -> Int? { model.prefs.sections.firstIndex { $0.id == id } }
    @discardableResult private func move(_ id: String, _ to: Int) -> Bool {
        var ids = model.prefs.sections.map(\.id)
        guard let from = place(id), from != to, ids.indices.contains(to) else { return false }
        ids.insert(ids.remove(at: from), at: to)
        return model.prefer("Order of Today saved", ["sections": ids])
    }
    private func step(_ name: String, _ icon: String, _ id: String, _ by: Int) -> some View {
        let to = (place(id) ?? 0) + by, can = model.prefs.sections.indices.contains(to)
        return Button { move(id, to) } label: { Image(systemName: icon).iconFont(14, weight: .semibold).foregroundStyle(Color.ink).frame(width: 44, height: 48).contentShape(Rectangle()) }
            .accessibilityLabel(name).disabled(!can).opacity(can ? 1 : 0.35)
    }
    /// Only the late sections fold by themselves, when they are long.
    private func state(_ id: String, _ name: String) -> some View {
        let auto = Planner.oldFolds[id] != nil
        let choices: [(Int, String)] = (auto ? [(0, "Folds when long")] : []) + [(1, "Open"), (2, "Collapsed")]
        let folded = model.folded(id), now = folded == true ? 2 : folded == false || !auto ? 1 : 0
        let set: (Int) -> Void = { new in model.fold(id, new == 2 ? true : new == 1 && auto ? false : nil) }
        return Menu {
            Picker(name, selection: Binding(get: { now }, set: set)) { ForEach(choices, id: \.0) { Text($0.1).tag($0.0) } }
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text(name).foregroundStyle(Color.ink)
                Text(choices.first { $0.0 == now }?.1 ?? "").font(.type(.bodySm)).foregroundStyle(Color.muted)
            }.multilineTextAlignment(.leading).padding(.leading, 16).padding(.vertical, 8).frame(maxWidth: .infinity, minHeight: 48, alignment: .leading).contentShape(Rectangle())
        }
    }
}
