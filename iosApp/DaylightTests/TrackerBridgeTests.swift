import Foundation
import Testing
import UserNotifications
import class DaylightShared.AlertScheduler
@testable import Daylight

/// Exercises the actual Swift JSON bridge and SQLDelight store, without requesting device permissions.
@MainActor
struct TrackerBridgeTests {
    private func withPlanner(_ test: (Planner) throws -> Void) throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let model = Planner(path: folder.appending(path: "trackers.sqlite").path)
        try test(model)
    }

    private func starter(_ kind: String, _ model: Planner) throws -> Tracker {
        try #require(model.state.tracking.starters.first { $0.starterKind == kind })
    }

    private func create(_ tracker: Tracker, _ model: Planner) throws -> Tracker {
        let ids = Set(model.state.tracking.trackers.map(\.id))
        try #require(model.send("saveTracker", ["tracker": tracker.payload]))
        return try #require(model.state.tracking.trackers.first { !ids.contains($0.id) })
    }

    private func batch(_ engine: AlertScheduler, pending: [DeviceReminder] = []) throws -> ReminderReport {
        let json = String(decoding: try JSONEncoder().encode(pending), as: UTF8.self)
        let raw = engine.prepare(pendingJson: json, allowed: true)
        let report = try JSONDecoder().decode(ReminderReport.self, from: Data(raw.utf8))
        try #require(engine.acknowledge(revision: report.revision, failuresJson: "{}"))
        return report
    }

    @Test func everyStarterAcceptsAWeekOfLogs() throws {
        try withPlanner { model in
            model.store.setUnlocked(unlocked: true)
            model.reload()
            let starters = model.state.tracking.starters
            #expect(Set(starters.compactMap(\.starterKind)) == [
                "hobby", "fitness", "period", "food", "water", "sleep", "mood",
                "medication", "weight", "reading", "meditation", "spending"
            ])
            #expect(starters.count == 13)
            for var template in starters {
                if template.starterKind == nil {
                    template.fields = [TrackField(id: "count", name: "Sessions", type: "count")]
                }
                if let book = template.fields.firstIndex(where: { $0.id == "book" }) {
                    template.fields[book].options = [TrackOption(id: "book1", name: "Dune")]
                }
                let saved = try create(template, model)
                let values = try saved.fields.filter { $0.required && !$0.hidden && $0.type != "derived" }.map { field in
                    switch field.type {
                    case "single", "multi":
                        let first = try #require(field.options.first)
                        return TrackValue(fieldId: field.id, choices: [first.id])
                    case "time": return TrackValue(fieldId: field.id, value: field.id == "bed" ? "23:00" : "07:00")
                    case "yesNo": return TrackValue(fieldId: field.id, value: "true")
                    case "text": return TrackValue(fieldId: field.id, value: "Lunch")
                    default: return TrackValue(fieldId: field.id, value: "3")
                    }
                }
                for days in 0..<7 {
                    let at = Int64(model.now.daysLater(-days).timeIntervalSince1970 * 1000)
                    try #require(model.send("logEntry", ["trackerId": saved.id, "at": at, "values": values.map(\.payload)]))
                }
                let entries = model.state.tracking.logs(saved.id)
                #expect(entries.count == 7)
                #expect(Set(entries.map(\.day)).count == 7)
                if saved.starterKind == "sleep" { #expect(entries.allSatisfy { $0.value("duration") == "480" }) }
            }
            #expect(model.state.tracking.active.count == 13)
            #expect(model.state.tracking.entries.count == 91)
        }
    }

    @Test func repeatedNotificationCompletesOnlyOneLinkedOccurrenceAndUndoRemovesLog() throws {
        try withPlanner { model in
            let fitness = try create(starter("fitness", model), model)
            let date = Dates.day(model.now.daysLater(2))
            let series = RepeatRule(startDate: date, times: ["07:00"], count: 3)
            try #require(model.send("createTask", ["title": "Morning run", "repeatRule": series.payload,
                "alerts": [TaskReminder(anchor: "occurrence").payload]]))
            let item = try #require(model.state.visible.first)
            let values = [TrackValue(fieldId: "workout", choices: ["run"]), TrackValue(fieldId: "duration", value: "32")]
            try #require(model.send("linkTracker", ["taskId": item.id, "trackerId": fitness.id, "values": values.map(\.payload)]))
            let engine = AlertScheduler(store: model.store)
            let original = try batch(engine).add
            #expect(original.count == 3)
            let first = try #require(original.first)
            let request = try first.request(timeSensitive: false)
            let raw = try #require(request.content.userInfo["delivery"] as? String)
            for _ in 0..<2 {
                #expect(engine.respond(payload: raw, action: "complete", authenticated: false))
            }
            model.reload()
            let logs = model.state.tracking.logs(fitness.id)
            #expect(logs.count == 1)
            #expect(logs.first?.source == "task")
            #expect(logs.first?.sourceId == first.occurrenceId)
            #expect(logs.first?.value("duration") == "32")
            let changed = try batch(engine, pending: original)
            #expect(changed.remove == [first.key])
            #expect(changed.add.isEmpty)
            try #require(model.send("undo"))
            #expect(model.state.tracking.logs(fitness.id).isEmpty)
            let restored = try batch(engine, pending: Array(original.dropFirst()))
            #expect(restored.add.map(\.key) == [first.key])
        }
    }

    @Test func gymSuggestionCarriesFitnessPrefillsInOneUndoableCommand() throws {
        try withPlanner { model in
            let fitness = try create(starter("fitness", model), model)
            try #require(model.send("createList", ["name": "Health"]))
            let folder = try #require(model.state.folders.first)
            let values = [TrackValue(fieldId: "workout", choices: ["strength"]), TrackValue(fieldId: "duration", value: "60")]
            for n in 1...3 {
                let existing = Set(model.state.visible.map(\.id))
                let block = WorkBlock(date: Dates.day(model.now.daysLater(n)), time: "07:00", durationMin: 60)
                try #require(model.send("createTask", ["title": "Gym", "listId": folder.id, "block": block.payload]))
                let task = try #require(model.state.visible.first { !existing.contains($0.id) })
                try #require(model.send("linkTracker", ["taskId": task.id, "trackerId": fitness.id, "values": values.map(\.payload)]))
            }
            let setup = try #require(model.parse("gy", list: folder.id).suggestions.first)
            #expect(setup.name == "Gym")
            #expect(setup.listId == folder.id)
            #expect(setup.trackerLink?.trackerId == fitness.id)
            let block = try #require(setup.block)
            #expect(block.time == "07:00")
            #expect(block.durationMin == 60)
            let existing = Set(model.state.visible.map(\.id))
            try #require(model.send("createTask", ["title": setup.name, "listId": folder.id,
                "block": block.payload, "suggestionId": setup.id]))
            let created = try #require(model.state.visible.first { !existing.contains($0.id) })
            let link = try #require(model.state.tracking.links.first { $0.taskId == created.id })
            #expect(link.trackerId == fitness.id)
            #expect(link.values.first { $0.fieldId == "workout" }?.choices == ["strength"])
            try #require(model.send("undo"))
            #expect(model.state.item(created.id) == nil)
            #expect(!model.state.tracking.links.contains { $0.taskId == created.id })
        }
    }

    @Test func privatePeriodIsRedactedAndNeverOffersQuickLog() throws {
        try withPlanner { model in
            model.store.setUnlocked(unlocked: true)
            var period = try starter("period", model)
            #expect(period.isPrivate)
            period.name = "Personal cycle history"
            period.repeatRule = RepeatRule(startDate: Dates.day(model.now.daysLater(1)), times: ["09:00"], count: 2)
            let saved = try create(period, model)
            let flow = TrackValue(fieldId: "flow", choices: ["medium"])
            let note = TrackValue(fieldId: "note", value: "Confidential note")
            try #require(model.send("logEntry", ["trackerId": saved.id, "values": [flow.payload, note.payload]]))
            model.store.setUnlocked(unlocked: false)
            model.reload()
            #expect(model.state.tracking.item(saved.id)?.locked == true)
            #expect(model.state.tracking.logs(saved.id).isEmpty)
            #expect(!model.store.snapshot().contains(note.value))
            let engine = AlertScheduler(store: model.store)
            let report = try batch(engine)
            let item = try #require(report.add.first)
            let request = try item.request(timeSensitive: false)
            #expect(request.content.title == "Daylight reminder")
            #expect(request.content.categoryIdentifier == "dl.log")
            let payload = try #require(request.content.userInfo["delivery"] as? String)
            #expect(!payload.contains(period.name))
            #expect(!payload.contains(note.value))
            #expect(!model.send("logEntry", ["trackerId": saved.id, "occurrenceId": item.occurrenceId,
                                             "alertId": item.alertId, "quick": true]))
        }
    }

    @Test func taskAndTrackerDeliveriesShareOneRollingBudget() throws {
        try withPlanner { model in
            let start = Dates.day(model.now.daysLater(2))
            let taskRule = RepeatRule(startDate: start, times: ["10:00"], count: 70)
            try #require(model.send("createTask", ["title": "Daily walk", "repeatRule": taskRule.payload,
                "alerts": [TaskReminder(anchor: "occurrence").payload]]))
            let engine = AlertScheduler(store: model.store)
            let initial = try batch(engine)
            #expect(initial.add.count == 60)
            var water = try starter("water", model)
            water.repeatRule = RepeatRule(startDate: start, times: ["09:00"], count: 70)
            let saved = try create(water, model)
            let mixed = try batch(engine, pending: initial.add)
            #expect(mixed.scheduled == 60)
            #expect(mixed.coverage != nil)
            #expect(Set(mixed.remove) == Set(initial.add.suffix(30).map(\.key)))
            #expect(mixed.add.count == 30)
            #expect(mixed.add.allSatisfy { $0.ownerId == saved.id && $0.category == "quickLog" })
            let requests = Array(initial.add.prefix(30)) + mixed.add
            #expect(Set(requests.map(\.key)).count == 60)
            let stable = try batch(engine, pending: requests)
            #expect(stable.add.isEmpty && stable.remove.isEmpty)
            let first = try #require(mixed.add.first)
            for _ in 0..<2 {
                try #require(model.send("logEntry", ["trackerId": saved.id, "quick": true,
                    "occurrenceId": first.occurrenceId, "alertId": first.alertId]))
            }
            #expect(model.state.tracking.logs(saved.id).count == 1)
            #expect(model.state.tracking.logs(saved.id).first?.sourceId == first.occurrenceId + "/" + first.alertId)
        }
    }

    @Test func quickIncrementIsOnlyOfferedForSmallCounts() {
        #expect(Tracker.quickIncrement(quick: true, goalTarget: 9))
        #expect(Tracker.quickIncrement(quick: true, goalTarget: nil))
        #expect(Tracker.quickIncrement(quick: true, goalTarget: 99))
        #expect(!Tracker.quickIncrement(quick: true, goalTarget: 100))
        #expect(!Tracker.quickIncrement(quick: true, goalTarget: 8000))
        #expect(!Tracker.quickIncrement(quick: false, goalTarget: 5))
    }

    @Test func largeCountGoalOpensTheLogSheetInsteadOfAddingOne() throws {
        try withPlanner { model in
            var steps = try starter("water", model)
            steps.name = "Steps"
            steps.goal?.target = 8000
            let saved = try create(steps, model)
            #expect(saved.quick)
            #expect(!saved.quickIncrement)
            model.trackLog(saved, quick: true)
            #expect(model.state.tracking.logs(saved.id).isEmpty)
            guard case .trackLog = model.modal else { Issue.record("Expected the log sheet"); return }
            model.modal = nil

            let water = try create(try starter("water", model), model)
            #expect(water.quickIncrement)
            model.trackLog(water, quick: true)
            #expect(model.state.tracking.logs(water.id).count == 1)
        }
    }

    @Test func ringLabelsUseCompactDurations() {
        let duration = TrackField(name: "Duration", type: "duration", unit: "min", displayUnit: "min")
        #expect(Tracker.ringLabel(348, field: duration) == "5h48")
        #expect(Tracker.ringLabel(378, field: duration) == "6h18")
        #expect(Tracker.ringLabel(365, field: duration) == "6h05")
        #expect(Tracker.ringLabel(420, field: duration) == "7h")
        #expect(Tracker.ringLabel(45, field: duration) == "45m")
        let water = TrackField(name: "Amount", type: "number", unit: "ml", displayUnit: "ml")
        #expect(Tracker.ringLabel(250, field: water) == "250")
        #expect(Tracker.ringLabel(3, field: nil) == "3")
    }

    @Test func weekDotsSeparateLoggedFromGoalMet() {
        let daily = TrackGoal(period: "day", target: 9)
        #expect(TrackDayMark.day(total: 9, logged: true, goal: daily, ended: false) == .met)
        #expect(TrackDayMark.day(total: 3, logged: true, goal: daily, ended: true) == .logged)
        #expect(TrackDayMark.day(total: 0, logged: false, goal: daily, ended: true) == .empty)
        let limit = TrackGoal(period: "day", target: 2, atMost: true)
        #expect(TrackDayMark.day(total: 1, logged: true, goal: limit, ended: false) == .logged)
        #expect(TrackDayMark.day(total: 1, logged: true, goal: limit, ended: true) == .met)
        #expect(TrackDayMark.day(total: 3, logged: true, goal: limit, ended: true) == .logged)
    }

    @Test func weekDotsPreferTheSharedWeekField() throws {
        let tracker = Tracker(id: "w", name: "Water", fields: [], starterKind: "water", icon: "drop", color: "blue", isPrivate: false,
                              checkIn: "auto", goal: TrackGoal(period: "day", target: 9), repeatRule: nil, alerts: [],
                              healthRead: false, healthWrite: false, archived: false, order: 0, deletedAt: nil)
        func progress(_ week: String) throws -> TrackProgress {
            let json = #"{"trackerId":"w","due":true,"todayCount":0,"total":0,"met":false,"streak":0,"best":0,"missed":0,"completed":0,"doses":[],"scheduled":0,"taken":0"# + week + "}"
            return try JSONDecoder().decode(TrackProgress.self, from: Data(json.utf8))
        }
        let days = ["2026-12-14", "2026-12-15", "2026-12-16", "2026-12-17"]
        let week = #","week":[{"day":"2026-12-14","logged":true,"met":true,"excused":false},{"day":"2026-12-15","logged":true,"met":false,"excused":false},{"day":"2026-12-16","logged":false,"met":null,"excused":true},{"day":"2026-12-17","logged":false,"met":false,"excused":false}]"#
        let book = TrackData(trackers: [tracker], progress: [try progress(week)])
        #expect(book.weekMarks(tracker, days: days, today: "2026-12-17") == [.met, .logged, .excused, .empty])
        // Weekly goals send met = null: a logged day is a ring, not a filled dot.
        let weekly = #","week":[{"day":"2026-12-14","logged":true,"met":null,"excused":false}]"#
        #expect(TrackData(trackers: [tracker], progress: [try progress(weekly)]).weekMarks(tracker, days: ["2026-12-14"], today: "2026-12-17") == [.logged])
        // Older payloads without the field fall back to the local computation (no entries → grey).
        let legacy = TrackData(trackers: [tracker], progress: [try progress("")])
        #expect(legacy.stats("w")?.week == nil)
        #expect(legacy.weekMarks(tracker, days: days, today: "2026-12-17") == [.empty, .empty, .empty, .empty])
    }

    @Test func lockedTrackersAreNumberedWithoutRevealingNames() {
        func locked(_ id: String, order: Int) -> Tracker {
            Tracker(id: id, name: "Private", fields: [], starterKind: nil, icon: "lock", color: "slate", isPrivate: true,
                    checkIn: "auto", goal: nil, repeatRule: nil, alerts: [], healthRead: false, healthWrite: false,
                    archived: false, order: order, deletedAt: nil)
        }
        var open = locked("open", order: 0)
        open.name = "Walking"
        open.isPrivate = false
        let book = TrackData(trackers: [open, locked("a", order: 1), locked("b", order: 2)])
        #expect(book.displayName(book.trackers[0]) == "Walking")
        #expect(book.displayName(book.trackers[1]) == "Private 1")
        #expect(book.displayName(book.trackers[2]) == "Private 2")
        #expect(TrackData(trackers: [locked("a", order: 0)]).displayName(locked("a", order: 0)) == "Private")
    }

    @Test func everyFieldTypeStartsReadyToSave() throws {
        try withPlanner { model in
            for type in TrackField.types where type != "derived" {
                var custom = try #require(model.state.tracking.starters.first { $0.starterKind == nil })
                custom.name = "My " + type
                custom.fields = [.fresh(type)]
                #expect(custom.missing == nil)
                #expect(model.send("saveTracker",["tracker":custom.payload]), "\(type): \(model.error ?? "")")
            }
            #expect(TrackField.fresh("duration").unit == "min")
            #expect(TrackField.fresh("derived").formula == "sum")
        }
    }

    @Test func missingSaysWhatToFix() throws {
        try withPlanner { model in
            var t = try #require(model.state.tracking.starters.first { $0.starterKind == nil })
            t.name = " "
            #expect(t.missing == "Enter a tracker name.")
            t.name = "Gym"
            #expect(t.missing == "Add at least one visible field that isn’t Derived.")
            t.fields = [.fresh("number"),.fresh("derived")]
            #expect(t.missing == "Choose two or more number fields for “Derived”.")
            t.fields.append(.fresh("number"))
            t.fields[1].inputs = [t.fields[0].id,t.fields[2].id]
            #expect(t.missing == nil)
            t.goal = TrackGoal(fieldId:"gone")
            #expect(t.missing == "Choose a goal target.")
            t.goal = nil
            t.fields[0].name = ""
            #expect(t.missing == "Give every field a name.")
        }
    }

    @Test func savingDropsBlankOptionsAndReadsACommaDose() throws {
        try withPlanner { model in
            var t = try #require(model.state.tracking.starters.first { $0.starterKind == nil })
            t.name = "Mood"
            var field = TrackField.fresh("single")
            field.options = [TrackOption(name:"Good"),TrackOption(name:"  ")]
            t.fields = [field]
            #expect(t.cleaned(saved:nil).fields[0].options.map(\.name) == ["Good"])
            #expect(model.send("saveTracker",["tracker":t.cleaned(saved:nil).payload]))
            // A saved option can't be dropped by clearing its name; the editor asks for one instead.
            var saved = try #require(model.state.tracking.active.first)
            saved.fields[0].options[0].name = ""
            #expect(saved.cleaned(saved:model.state.tracking.item(saved.id)).missing == "Give every option in “Choice” a name.")

            var medicine = try #require(model.state.tracking.starters.first { $0.starterKind == "medication" })
            medicine.name = "Iron"
            #expect(medicine.missing == "Enter your prescribed dose and its unit.")
            let dose = try #require(medicine.fields.firstIndex { $0.id == "dose" })
            medicine.fields[dose].defaultValue = "2,5"
            #expect(medicine.cleaned(saved:nil).fields[dose].defaultValue == "2.5")
            #expect(medicine.cleaned(saved:nil).missing == nil)
        }
    }
}
