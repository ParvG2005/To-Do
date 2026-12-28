import SwiftUI

/// One amount to log. `value` is what is stored and `shown` the same in the unit people read: a glass is 250 ml.
struct QuickAmount: Decodable, Equatable, Hashable, Sendable { let value: String; let shown: Double }

/// How a tracker is logged with one tap, and what was chosen for its own page.
struct QuickTracker: Decodable, Equatable, Sendable {
    let trackerId: String
    var type: String?
    let unit: String
    let amounts: [QuickAmount]
    let from: String
    /// A tap is not enough: a dose, or another field has to be filled in.
    let sheet: Bool
    let favorite, milestones: Bool
}
extension ProgressReader {
    func quickLogs() -> [QuickTracker]? {
        struct Reply: Decodable { let trackers: [QuickTracker] }
        return (try? JSONDecoder().decode(Reply.self, from: Data(store.quickLogs().utf8)))?.trackers
    }
}

/// "250 ml", "1.5 L", "30m", or the number alone when it has no unit.
func amountText(_ amount: Double, _ unit: String) -> String {
    func short(_ n: Double) -> String { n.formatted(.number.precision(.fractionLength(0...2))) }
    if unit == "min" { return Int(amount.rounded()).durationLabel }
    if unit == "ml", amount >= 1000 { return short(amount / 1000) + " L" }
    // "1 cup". A short unit such as "lbs" is an abbreviation and stays.
    let one = amount == 1 && unit.count > 3 && unit.hasSuffix("s") && !unit.hasSuffix("ss")
    return unit.isEmpty ? short(amount) : short(amount) + " " + (one ? String(unit.dropLast()) : unit)
}
/// A number as people type it, or nil when it is not above 0.
func typedAmount(_ text: String) -> Double? {
    Double(text.clean.replacingOccurrences(of: ",", with: ".")).flatMap { $0.isFinite && $0 > 0 ? $0 : nil }
}

extension Tracker {
    private static let amounts: Set = ["count", "number", "duration"]
    private var open: [TrackField] { fields.filter { !$0.hidden && $0.type != "derived" } }
    /// The field an amount goes into, chosen as the shared QuickLog does: the one the goal counts, else the only one that
    /// must be filled in, else the first number.
    var logField: TrackField? {
        let required = open.filter(\.required)
        return open.first { $0.id == goal?.fieldId && Self.amounts.contains($0.type) }
            ?? (required.count == 1 ? required.first { Self.amounts.contains($0.type) || $0.type == "yesNo" } : nil)
            ?? open.first { Self.amounts.contains($0.type) }
    }
    /// The field that one tap fills in, when that is all there is to say.
    var oneTap: TrackField? {
        guard quickIncrement, starterKind != "medication", let field = logField, field.required, ["count", "yesNo"].contains(field.type) else { return nil }
        return field
    }
    /// What the message says: "Water · 250 ml added". A Private tracker never says what was logged.
    func logged(_ amount: QuickAmount) -> String {
        guard !isPrivate, let field = logField else { return "Entry logged" }
        return field.type == "yesNo" ? name + " · logged" : name + " · " + amountText(amount.shown, field.quickUnit) + " added"
    }
}
extension TrackField {
    /// Glasses are read as millilitres, so that a button says what is really in it.
    var quickUnit: String { displayUnit == "glasses" ? "ml" : displayUnit }
    /// A stored value in that unit.
    func quickShown(_ value: Double) -> Double { displayUnit == "glasses" ? (convert(value) * 250).rounded() : convert(value) }
}
extension TrackData {
    /// A log of the same few minutes that `input` would repeat: a dose that was also taken, or the same values of a Private
    /// tracker. An answer to the same `occurrence` is a correction, not a repeat.
    func repeated(_ t: Tracker, _ input: [TrackValue], at: Int64, occurrence: String?) -> TrackEntry? {
        guard t.isPrivate || t.starterKind == "medication" else { return nil }
        let taken = t.fields.first { $0.role == "medicationTaken" }?.id
        let times = Set(t.fields.filter { $0.type == "time" }.map(\.id))
        func same(_ values: [TrackValue]) -> [TrackValue] { values.filter { !times.contains($0.fieldId) }.sorted { $0.fieldId < $1.fieldId } }
        return logs(t.id).first { entry in
            guard abs(entry.at - at) <= 5 * 60_000, occurrence == nil || entry.sourceId != occurrence else { return false }
            if let taken { return entry.value(taken) == "true" && input.contains { $0.fieldId == taken && $0.value == "true" } }
            return same(entry.values) == same(input)
        }
    }
}

/// Asked before a sensitive tracker is logged.
struct LogQuestion { let title, message, button: String; let act: () -> Void }

extension EnvironmentValues {
    /// How much of a page the bar at the bottom covers. What a page pins to its own bottom goes above it.
    @Entry var bottomBar: CGFloat = 0
}
extension View {
    func asksBeforeLogging(_ model: Planner) -> some View {
        alert(model.logQuestion?.title ?? "", isPresented: Binding(get: { model.logQuestion != nil }, set: { if !$0 { model.logQuestion = nil } }), presenting: model.logQuestion) { question in
            Button(question.button) { question.act() }
            Button("Cancel", role: .cancel) {}
        } message: { Text($0.message) }
    }
}

/// What the person chooses for a tracker's own page. What is nil stays as it is.
struct TrackerChoices: Encodable {
    let trackerId: String
    var amounts: [Double]?
    var favorite, milestones: Bool?
}

extension Planner {
    /// How each tracker is logged, or nil before the first answer.
    var quickLogs: [QuickTracker]? { book.last("quickLogs", unlocked: state.unlocked) }
    func readQuickLogs() async {
        let reader = ProgressReader(store: store)
        await book.read("quickLogs", self) { reader.quickLogs() }
    }

    struct QuickLogRequest: Encodable {
        let trackerId: String
        var value: String?
        var amount: Double?
        var confirmed = false
    }
    /// Logs one amount. Medication and Private are asked about first, in the words of the shared store.
    func logQuick(_ t: Tracker, _ request: QuickLogRequest, said: String?) {
        struct Reply: Decodable {
            struct Again: Decodable { let entryId: String }
            var confirm: Bool?
            var again: Again?
            var error: String?
            var logged: QuickAmount?
        }
        guard let data = try? JSONEncoder().encode(request) else { return }
        let answer = store.quickLog(request: String(decoding: data, as: UTF8.self))
        let reply = try? JSONDecoder().decode(Reply.self, from: Data(answer.utf8))
        if reply?.confirm == true {
            logQuestion = LogQuestion(title: [t.name, said].compactMap(\.self).joined(separator: " · "), message: reply?.error ?? "",
                                      button: reply?.again == nil ? "Log" : "Log again") { [weak self] in
                var agreed = request
                agreed.confirmed = true
                self?.logQuick(t, agreed, said: said)
            }
            return
        }
        if let id = save(reply?.logged.map(t.logged), { _ in answer })?.id { writeHealth(id) }
    }
    func choose(_ choices: TrackerChoices, _ message: String) -> Bool {
        guard let data = try? JSONEncoder().encode(choices) else { return false }
        return save(message) { $0.saveTrackerChoices(choices: String(decoding: data, as: UTF8.self)) } != nil
    }
    /// The person's order, with the favourites first.
    func favouritesFirst(_ trackers: [Tracker]) -> [Tracker] {
        let stars = Set((quickLogs ?? []).filter(\.favorite).map(\.trackerId))
        return trackers.filter { stars.contains($0.id) } + trackers.filter { !stars.contains($0.id) }
    }
}

/// The amounts of a tracker as buttons, with one for any other amount. On a tile they stand in two equal columns.
struct LogButtons: View {
    @Environment(Planner.self) private var model
    @Environment(\.dynamicTypeSize) private var size
    let t: Tracker, quick: QuickTracker
    var tile = false
    @State private var asking = false
    @State private var text = ""
    private struct Choice: Identifiable { let title, spoken: String; var quiet = false; let act: () -> Void; var id: String { spoken } }
    private var choices: [Choice] {
        if quick.sheet { return [Choice(title: "Log", spoken: "Log " + t.name) { model.trackLog(t) }] }
        if quick.type == "yesNo" { return [Choice(title: "Done", spoken: "Log " + t.name) { model.logQuick(t, .init(trackerId: t.id, value: "true"), said: nil) }] }
        return quick.amounts.map { amount in
            let shown = amountText(amount.shown, quick.unit)
            return Choice(title: quick.unit.isEmpty ? "+" + shown : shown, spoken: "Log \(shown) to \(t.name)") {
                model.logQuick(t, .init(trackerId: t.id, value: amount.value), said: shown)
            }
        } + [Choice(title: "Other", spoken: "Log another amount to " + t.name, quiet: true) { text = ""; asking = true }]
    }
    var body: some View {
        Group {
            if tile {
                let columns = choices.count == 1 ? 1 : 2
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: columns), spacing: 0) {
                    ForEach(choices) { button($0).frame(maxWidth: .infinity) }
                }
            } else {
                Wrap(spacing: 6) { ForEach(choices) { button($0) } }
            }
        }.alert(t.name, isPresented: $asking) {
            TextField(quick.unit.isEmpty ? "Amount" : "Amount in " + quick.unit, text: $text).numberKeys(decimal: true)
            Button("Log") {
                guard let amount = typedAmount(text) else { return }
                model.logQuick(t, .init(trackerId: t.id, amount: amount), said: amountText(amount, quick.unit))
            }.disabled(typedAmount(text) == nil)
            Button("Cancel", role: .cancel) {}
        }
    }
    /// The pill is drawn inside a 44 pt target.
    private func button(_ choice: Choice) -> some View {
        Button(action: choice.act) {
            Text(choice.title).font(.type(.labelLg)).multilineTextAlignment(.center)
                .foregroundStyle(choice.quiet ? Color.ink : Color.blueInk)
                .padding(.horizontal, tile ? 6 : 14).padding(.vertical, 6).frame(maxWidth: tile ? .infinity : nil, minHeight: 34)
                .background(choice.quiet ? Color.tray : Color.wash, in: Capsule()).padding(.vertical, 5)
                .frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityLabel(choice.spoken.inWords)
    }
}

/// What the person chooses for this tracker: a star, its amounts and its milestones.
struct ChoiceRows: View {
    @Environment(Planner.self) private var model
    let t: Tracker, quick: QuickTracker
    /// The switches answer at once; `quick` is read again in the background.
    @State private var favorite: Bool?
    @State private var milestones: Bool?
    var body: some View {
        VStack(spacing: 0) {
            toggle("Favourite", "Comes first in Track", favorite ?? quick.favorite) { on in
                if model.choose(TrackerChoices(trackerId: t.id, favorite: on), on ? "Added to favourites" : "Removed from favourites") { favorite = on }
            }
            Divider()
            if !quick.sheet, quick.type != "yesNo" {
                Button { model.modal = .trackAmounts(t.id) } label: {
                    HStack {
                        words("Quick amounts", quick.amounts.isEmpty ? "None yet" : quick.amounts.map { amountText($0.shown, quick.unit) }.joined(separator: ", "))
                        Spacer(minLength: 8)
                        Image(systemName: "chevron.right").iconFont(12, weight: .semibold).foregroundStyle(Color.muted).accessibilityHidden(true)
                    }.padding(.horizontal, 16).padding(.vertical, 8).frame(minHeight: 48).contentShape(Rectangle())
                }.buttonStyle(.plain)
                Divider()
            }
            toggle("Milestones", "Marks for 7, 30, 100 days and more", milestones ?? quick.milestones) { on in
                if model.choose(TrackerChoices(trackerId: t.id, milestones: on), on ? "Milestones on" : "Milestones off") { milestones = on }
            }
        }.onChange(of: quick) { favorite = nil; milestones = nil }
    }
    private func words(_ title: String, _ note: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).foregroundStyle(Color.ink)
            LengthText(note).font(.type(.bodySm)).foregroundStyle(Color.muted)
        }.multilineTextAlignment(.leading)
    }
    private func toggle(_ title: String, _ note: String, _ on: Bool, _ set: @escaping (Bool) -> Void) -> some View {
        Toggle(isOn: Binding(get: { on }, set: set)) { words(title, note) }.tint(.action).padding(.horizontal, 16).padding(.vertical, 8).frame(minHeight: 48)
    }
}

/// Up to four amounts for the buttons of one tracker.
struct AmountsSheet: View {
    @Environment(Planner.self) private var model
    @Environment(\.dismiss) private var dismiss
    let id: String
    @State private var amounts = [Double]()
    @State private var first = [Double]()
    @State private var text = ""
    @State private var read = false
    private var next: Double? { typedAmount(text).flatMap { amounts.contains($0) || amounts.count >= 4 ? nil : $0 } }
    var body: some View {
        let quick = model.quickLogs?.first { $0.trackerId == id }, unit = quick?.unit ?? ""
        EditorForm(title: "Quick amounts", enabled: !amounts.isEmpty && amounts != first, save: { save(amounts, "Quick amounts saved") },
                   changed: amounts != first || !text.clean.isEmpty, isPrivate: model.state.tracking.item(id)?.isPrivate != false) {
            Section {
                ForEach(amounts, id: \.self) { amount in
                    let shown = amountText(amount, unit)
                    HStack {
                        LengthText(shown)
                        Spacer()
                        Button { amounts.removeAll { $0 == amount } } label: { Image(systemName: "xmark").iconFont(14).foregroundStyle(Color.muted).frame(width: 44, height: 44).contentShape(Rectangle()) }
                            .buttonStyle(.plain).accessibilityLabel("Remove " + shown.inWords)
                    }
                }
                if amounts.count < 4 {
                    HStack {
                        TextField(unit.isEmpty ? "Amount" : "Amount in " + unit, text: $text).numberKeys(decimal: true).frame(minHeight: 44)
                        Button("Add") { if let next { amounts = (amounts + [next]).sorted(); text = "" } }.disabled(next == nil).frame(minWidth: 44, minHeight: 44)
                    }
                }
            } footer: { Text("Up to four. Until you choose, Daylight offers what you log most.").font(.type(.bodySm)).foregroundStyle(Color.muted) }
            if quick?.from == "chosen" {
                Button("Use the usual amounts") { if save([], "Usual amounts back") { dismiss() } }
            }
        }.onAppear {
            guard !read else { return }
            first = quick?.amounts.map(\.shown) ?? []
            amounts = first; read = true
        }
    }
    private func save(_ amounts: [Double], _ message: String) -> Bool { model.choose(TrackerChoices(trackerId: id, amounts: amounts), message) }
}
