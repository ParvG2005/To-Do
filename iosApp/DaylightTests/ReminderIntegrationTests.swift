import Foundation
import UserNotifications
import Testing
import DaylightShared
@testable import Daylight

@MainActor
struct ReminderIntegrationTests {
    private func planner() throws -> Planner {
        let root = FileManager.default.temporaryDirectory.appending(path:UUID().uuidString)
        try FileManager.default.createDirectory(at:root,withIntermediateDirectories:true)
        return Planner(path:root.appending(path:"Daylight.sqlite").path)
    }

    @Test func alertLabelsFollowTimeFormat() {
        let onTheDay = TaskReminder(id:"a", time:"09:30")
        #expect(onTheDay.label("24") == "On the day · 09:30")
        #expect(onTheDay.label("12") == "On the day · 9:30 AM")
        let dayBefore = TaskReminder(id:"b", daysBefore:1, time:"18:00")
        #expect(dayBefore.label("24") == "1 day before · 18:00")
        #expect(dayBefore.label("12") == "1 day before · 6 PM")
        #expect("07:05".reminderTime("24") == "07:05")
    }

    /// A daily alert always has dates that lie too far ahead. It is only in doubt when none of them will ring.
    @Test func laterDatesOfARepeatAreNoFault() throws {
        let model = try planner(), engine = AlertScheduler(store:model.store)
        let rule = RepeatRule(startDate:Dates.day(model.now.daysLater(1)),times:["07:30"])
        #expect(model.send("createTask",["title":"Water plants","repeatRule":rule.payload,"alerts":[TaskReminder(id:"",anchor:"occurrence").payload]]))
        for n in 0..<70 {
            #expect(model.send("createTask",["title":"Task \(n)","deadline":["date":Dates.day(model.now.daysLater(n < 58 ? 2 : 4)),"time":"07:30"]]))
        }
        let raw = engine.prepare(pendingJson:"[]",allowed:true)
        let report = try JSONDecoder().decode(ReminderReport.self,from:Data(raw.utf8))
        let daily = try #require(model.state.visible.first { $0.title == "Water plants" })
        let alert = try #require(daily.alerts.first)
        #expect(report.beyond[daily.id] == [alert.id])
        let service = ReminderService()
        service.report = report
        service.ringing = ReminderService.ringing(kept:[],report)
        #expect(service.silent(daily.id).isEmpty, "Its next date rings")
        let far = try #require(model.state.visible.first { $0.title == "Task 69" })
        #expect(service.silent(far.id) == far.alerts.map(\.id) && !far.alerts.isEmpty)
        // What is on the phone already counts, unless it is taken off.
        let kept = try #require(report.add.first { $0.ownerId == daily.id })
        #expect(ReminderService.ringing(kept:[kept],ReminderReport()) == [daily.id + "/" + alert.id])
        #expect(ReminderService.ringing(kept:[kept],ReminderReport(remove:[kept.key])).isEmpty)
    }

    @Test func authorizationAndReconciliation() throws {
        let model = try planner()
        let day = Dates.day(model.now.daysLater(2))
        let engine = AlertScheduler(store:model.store)
        #expect(model.send("createTask",["title":"Water plants","deadline":["date":day,"time":"07:30"]]))
        func batch(_ pending:String, _ allowed:Bool) throws -> ReminderReport {
            let raw = engine.prepare(pendingJson:pending,allowed:allowed)
            let result = try JSONDecoder().decode(ReminderReport.self,from:Data(raw.utf8))
            #expect(engine.acknowledge(revision:result.revision,failuresJson:"{}"))
            return result
        }
        let denied = try batch("[]",false)
        #expect(denied.hasAlerts && denied.add.isEmpty)
        let allowed = try batch("[]",true)
        let first = try #require(allowed.add.first)
        let request = try first.request(timeSensitive:true)
        #expect(request.identifier == first.key)
        #expect(request.content.title == "Water plants")
        #expect(request.content.interruptionLevel == .timeSensitive)
        let trigger = try #require(request.trigger as? UNCalendarNotificationTrigger)
        let fire = try #require(trigger.nextTriggerDate())
        #expect(abs(fire.timeIntervalSince(first.date)) < 1)
        let raw = try #require(request.content.userInfo["delivery"] as? String)
        let pending = "[" + raw + "]"
        let stable = try batch(pending,true)
        #expect(stable.add.isEmpty && stable.remove.isEmpty)
        let revoked = try batch(pending,false)
        #expect(revoked.remove == [first.key])
        let complete = engine.respond(payload:raw,action:"complete",authenticated:false)
        #expect(complete)
        let second = engine.respond(payload:raw,action:"complete",authenticated:false)
        #expect(second)
        model.reload()
        #expect(model.state.visible.first?.history.count == 1)
        let after = try batch(pending,true)
        #expect(after.remove == [first.key])
    }

    @Test func privateNotificationPayload() throws {
        let model = try planner()
        model.lock = PrivateLock(canAuthenticate:{true},authenticate:{ _ in true })
        model.store.setUnlocked(unlocked:true)
        #expect(model.send("createList",["name":"Personal","isPrivate":true]))
        let folder = try #require(model.state.folders.first)
        #expect(model.send("createTask",["title":"Hidden title","listId":folder.id,"deadline":["date":Dates.day(model.now.daysLater(2))]]))
        model.store.setUnlocked(unlocked:false)
        let engine = AlertScheduler(store:model.store)
        let raw = engine.prepare(pendingJson:"[]",allowed:true)
        #expect(!raw.contains("Hidden title"))
        let batch = try JSONDecoder().decode(ReminderReport.self,from:Data(raw.utf8))
        let item = try #require(batch.add.first)
        let request = try item.request(timeSensitive:false)
        #expect(request.content.title == "Daylight reminder")
        #expect(request.content.categoryIdentifier == "dl.private")
    }
}
