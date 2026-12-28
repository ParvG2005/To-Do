import Foundation
import Testing
import DaylightShared
@testable import Daylight

/// What the Now & Next widget says, and where it leads. It reads its own locked store.
@MainActor @Suite(.serialized) struct NowNextTests {
    private func withLibrary(_ run: (TestLibrary) throws -> Void) throws {
        let library = try TestLibrary()
        try #require(library.app.send("settings", ["timeFormat": "12"]))
        let previous = SurfaceBridge.databasePath
        SurfaceBridge.databasePath = library.path
        defer { SurfaceBridge.databasePath = previous }
        try run(library)
    }
    /// Work that starts `minutes` from now, on a whole minute.
    private func block(_ minutes: Int, _ length: Int = 60) -> [String: Any] {
        let at = Date.now.addingTimeInterval(Double(minutes * 60))
        return WorkBlock(date: Dates.day(at), time: at.label("HH:mm"), zone: TimeZone.current.identifier, durationMin: length).payload
    }
    private func clock(_ minutes: Int) -> String {
        let at = Date.now.addingTimeInterval(Double(minutes * 60))
        return (Dates.day(at) == Dates.day(.now) ? "" : "tomorrow ") + Dates.clock(at, "12")
    }
    private func focus(_ library: TestLibrary, _ fields: [String: Any]) throws {
        let data = try JSONSerialization.data(withJSONObject: fields)
        let answer = library.app.store.startFocus(request: String(decoding: data, as: UTF8.self))
        try #require(answer.contains("\"ok\":true"), "\(answer)")
    }

    @Test func itSaysWhatIsNowAndNextUntilOneOfThemChanges() throws {
        try withLibrary { library in
            let now = Date.now
            #expect(try SurfaceBridge.nowNext(at: now).rows.isEmpty)
            let slides = try library.task("Draft slides", ["block": block(-10)])
            let call = try library.task("Call with Priya", ["block": block(180)])
            let read = try SurfaceBridge.nowNext(at: now)
            #expect(read.rows == [NowRow(id: "Now", detail: "until " + clock(50), title: "Draft slides", route: "task/" + slides),
                                  NowRow(id: "Next", detail: clock(180), title: "Call with Priya", route: "task/" + call)])
            // Read again when the first one ends, or at midnight.
            let end = Calendar.current.startOfDay(for: now.daysLater(1))
            #expect(abs(read.until.timeIntervalSince(min(now.addingTimeInterval(3000), end))) < 61)
            #expect(read.rows[0].url?.absoluteString == "daylight://task/" + slides)
        }
    }

    @Test func aDeadlineIsDue() throws {
        try withLibrary { library in
            let at = Date.now.daysLater(1)
            _ = try library.task("Essay", ["deadline": ["date": Dates.day(at), "time": "17:00", "zone": TimeZone.current.identifier]])
            #expect(try SurfaceBridge.nowNext(at: .now).rows.map(\.detail) == ["due tomorrow 5 PM"])
        }
    }

    @Test func aSessionStandsFirstAndTheSystemDrawsItsClock() throws {
        try withLibrary { library in
            let slides = try library.task("Draft slides", ["block": block(-10)])
            let call = try library.task("Call with Priya", ["block": block(180)])
            try focus(library, ["taskId": slides, "minutes": 15])
            var read = try SurfaceBridge.nowNext(at: .now)
            // The task in the session is not said twice.
            #expect(read.rows.map(\.id) == ["Focus", "Next"] && read.rows[0].title == "Draft slides" && read.rows[0].route == "focus" && read.rows[0].detail == nil)
            guard case let .down(_, to) = read.rows[0].clock else { Issue.record("A timer counts down"); return }
            #expect(abs(to.timeIntervalSinceNow - 900) < 5 && abs(read.until.timeIntervalSince(min(to, Calendar.current.startOfDay(for: Date.now.daysLater(1))))) < 1, "It changes when the timer ends")
            _ = library.app.store.pauseFocus()
            read = try SurfaceBridge.nowNext(at: .now)
            #expect(read.rows[0].detail == "paused" && read.rows[0].clock == nil)
            _ = library.app.store.resumeFocus()
            try focus(library, ["taskId": call, "replace": true])
            guard case let .up(from) = try SurfaceBridge.nowNext(at: .now).rows[0].clock else { Issue.record("A stopwatch counts up"); return }
            #expect(abs(from.timeIntervalSinceNow) < 5)
            // The call is also what comes next, and is not listed for that either.
            #expect(try SurfaceBridge.nowNext(at: .now).rows.map(\.title) == ["Call with Priya", "Draft slides"])
            // Its row opens the session.
            library.app.openSurface(try #require(URL(string: "daylight://focus")))
            #expect(library.app.path == [.focus])
        }
    }

    @Test func privateWorkHasNoNameAndNoWayIn() throws {
        try withLibrary { library in
            library.unlock()
            let list = try library.list("Secret", isPrivate: true)
            let visit = try library.task("Clinic visit", ["listId": list, "block": block(-10)])
            let second = try library.task("Second visit", ["listId": list, "block": block(180)])
            try focus(library, ["taskId": visit, "minutes": 25])
            let rows = try SurfaceBridge.nowNext(at: .now).rows
            #expect(rows.allSatisfy { $0.title == "Private" && $0.locked && ["today", "focus"].contains($0.route) } && rows.count >= 2, "\(rows)")
            let all = "\(rows)"
            for word in ["visit", "Secret", visit, second] { #expect(!all.contains(word)) }
            library.lock()
            library.app.openSurface(try #require(URL(string: "daylight://focus")))
            // It can be paused and finished, and is still without its name.
            #expect(library.app.path == [.focus] && library.app.session?.locked == true && library.app.session?.title == nil)
            _ = library.app.store.finishFocus(id: try #require(library.app.session?.id))
            library.app.tab = .lists
            library.app.openSurface(try #require(URL(string: "daylight://focus")))
            #expect(library.app.tab == .today && library.app.path.isEmpty, "A session that ended leaves Today")
        }
    }
}
