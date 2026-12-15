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
