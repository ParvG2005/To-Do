import Foundation
import Testing
import DaylightShared
@testable import Daylight

@MainActor
struct TrackerIntegrationTests {
    /// VoiceOver reads a name, never that of the symbol.
    @Test func everyIconAndColourHasAName() throws {
        let app = try TestLibrary().app
        let icons = TrackEdit.icons(app.state.tracking.starters)
        #expect(icons.count > 20)
        for icon in icons { #expect(TrackEdit.iconNames[icon] != nil, "\(icon)") }
        #expect(TrackEdit.name(icon:"figure.walk") == "Walking" && TrackEdit.name(icon:"figure.run") == "Running")
        #expect(Set(icons.map { TrackEdit.name(icon:$0) }).count == icons.count)
    }
    @Test func remindersAndEntriesUseOneQueue() throws {
        let root = FileManager.default.temporaryDirectory.appending(path:UUID().uuidString)
        try FileManager.default.createDirectory(at:root,withIntermediateDirectories:true)
        let planner = Planner(path:root.appending(path:"Daylight.sqlite").path)
        #expect(planner.state.tracking.starters.count == 13)
        var water = try #require(planner.state.tracking.starters.first { $0.starterKind == "water" })
        let tomorrow = Dates.day(planner.now.daysLater(1))
        water.repeatRule = Daylight.RepeatRule(startDate:tomorrow,times:["10:00","14:00","18:00"])
        water.alerts = [TaskReminder(id:"glass",anchor:"occurrence")]
        #expect(planner.send("saveTracker",["tracker":water.payload]))
        let tracker = try #require(planner.state.tracking.active.first)
        #expect(planner.send("createTask",["title":"Check seedlings","deadline":["date":tomorrow,"time":"07:30"]]))
        let engine = AlertScheduler(store:planner.store)
        let response = engine.prepare(pendingJson:"[]",allowed:true)
        let batch = try JSONDecoder().decode(ReminderReport.self,from:Data(response.utf8))
        #expect(batch.add.count == 60)
        #expect(batch.add.contains { $0.category == "task" })
        #expect(batch.add.contains { $0.category == "quickLog" && $0.ownerId == tracker.id })
        planner.trackLog(tracker,quick:true)
        #expect(planner.state.tracking.stats(tracker.id)?.total == 1)
        #expect(planner.send("undo"))
        #expect(planner.state.tracking.stats(tracker.id)?.total == 0)
    }

    @Test func recurringDefaultAndAdherence() throws {
        let root = FileManager.default.temporaryDirectory.appending(path:UUID().uuidString)
        try FileManager.default.createDirectory(at:root,withIntermediateDirectories:true)
        let model = Planner(path:root.appending(path:"Defaults.sqlite").path)
        var defaults = model.state.settings.alertDefaults
        defaults.recurringMin = -15
        #expect(model.send("alertDefaults",defaults.command))
        var water = try #require(model.state.tracking.starters.first { $0.starterKind == "water" })
        water.repeatRule = Daylight.RepeatRule(startDate:Dates.day(model.now),times:["14:00"])
        #expect(model.send("saveTracker",["tracker":water.payload]))
        #expect(model.state.tracking.active.first?.alerts.first?.offsetMin == -15)

        let earlier = model.now.daysLater(-4)
        var medication = try #require(model.state.tracking.starters.first { $0.starterKind == "medication" })
        model.store.setUnlocked(unlocked:true)
        medication.repeatRule = Daylight.RepeatRule(startDate:Dates.day(earlier),times:["09:00"],pauses:[
            .init(start:Dates.day(earlier.daysLater(1)),end:Dates.day(earlier.daysLater(1)))])
        #expect(model.send("saveTracker",["tracker":medication.payload]))
        let saved = try #require(model.state.tracking.active.first { $0.starterKind == "medication" })
        let count = model.adherence(trackerID:saved.id,start:earlier,end:model.now.daysLater(-1))
        #expect(count.scheduled == 3)
        #expect(count.taken == 0)
        model.store.setUnlocked(unlocked:false)
        let hidden = model.adherence(trackerID:saved.id,start:earlier,end:model.now.daysLater(-1))
        #expect(hidden.scheduled == 0)
    }
}
