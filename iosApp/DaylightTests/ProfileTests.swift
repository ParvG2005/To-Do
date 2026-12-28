import Foundation
import Testing
import UIKit
@testable import Daylight

/// A library in a file of its own, which can be made older between two openings.
@MainActor final class TestLibrary {
    let path: String
    private(set) var app: Planner
    var time: Date?
    init(weekday: Int = 4) throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        path = folder.appending(path: "Daylight.sqlite").path
        app = Planner(path: path)
        // Today is always the same day of the week as the app counts it, whenever the test runs.
        let first = (Calendar.current.component(.weekday, from: .now) - weekday + 7) % 7 + 1
        try #require(app.send("settings", ["firstWeekday": first]))
    }
    func reopen(clock: @escaping () -> Date = { .now }) { app = Planner(path: path, clock: clock) }
    /// Everything so far happened this many days earlier.
    func age(_ days: Int) { LibraryAge.move(path, days: days); reopen() }
    func day(_ n: Int) -> String { Dates.day(Date.now.daysLater(n)) }
    func list(_ name: String, isPrivate: Bool = false) throws -> String {
        try #require(app.send("createList", ["name": name, "isPrivate": isPrivate]))
        return try #require(app.state.folders.last { $0.name == name }).id
    }
    @discardableResult func task(_ title: String, _ fields: [String: Any] = [:]) throws -> String {
        try #require(app.send("createTask", fields.merging(["title": title]) { a, _ in a }))
        return try #require(app.state.tasks.last { $0.title == title }).id
    }
    func done(_ ids: String...) throws { try #require(app.send("completeTasks", ["ids": ids, "done": true])) }
    func block(_ n: Int, _ time: String = "09:00", _ minutes: Int = 60) -> [String: Any] {
        WorkBlock(date: day(n), time: time, zone: TimeZone.current.identifier, durationMin: minutes).payload
    }
    func unlock() { app.store.setUnlocked(unlocked: true); app.reload() }
    func lock() { app.syncPrivacy() }
}

/// The name question, the greeting, the first steps and what an export holds.
@MainActor struct ProfileTests {
    @Test func anOrdinaryOpenAsksOnceAndTheNameIsKept() throws {
        let library = try TestLibrary()
        library.app.asksName = true
        library.app.opened()
        #expect(library.app.welcoming)
        #expect(library.app.saveName("  ") == "Enter a name, or choose Not now.")
        #expect(library.app.saveName(String(repeating: "a", count: 61)) == "Use a name of up to 60 characters.")
        #expect(library.app.welcoming, "A refused name leaves the question open")
        #expect(library.app.saveName("  Asha ") == nil)
        #expect(!library.app.welcoming)
        #expect(library.app.person.greetingName == "Asha" && library.app.person.initials == "A")
        library.reopen()
        library.app.asksName = true
        library.app.opened()
        #expect(!library.app.welcoming && library.app.person.name == "Asha")
    }

    @Test func notNowIsAnAnswer() throws {
        let library = try TestLibrary()
        library.app.asksName = true
        library.app.opened()
        library.app.skipName()
        #expect(!library.app.welcoming && library.app.person.asked && library.app.person.name == nil)
        library.app.opened()
        #expect(!library.app.welcoming)
    }

    @Test func somethingOpenedFromOutsideGoesFirst() throws {
        let library = try TestLibrary()
        let id = try library.task("Mock test")
        let app = library.app
        app.asksName = true
        app.openSurface(try #require(URL(string: "daylight://task/\(id)")))
        app.opened()
        #expect(!app.welcoming && app.path == [.item(id)] && !app.person.asked)
        app.left()
        app.opened()
        #expect(app.welcoming, "The next ordinary open asks")
        app.openSurface(try #require(URL(string: "daylight://capture")))
        #expect(!app.welcoming && app.isCapturing && !app.person.asked)
        // It never covers a sheet that was left open.
        app.left()
        app.opened()
        #expect(!app.welcoming)
        app.modal = nil
        app.opened()
        #expect(app.welcoming)
    }

    @Test func theGreetingFollowsTheClockAndTheName() throws {
        let library = try TestLibrary()
        func greeting(_ hour: Int) -> String {
            library.reopen { Calendar.current.date(bySettingHour: hour, minute: 5, second: 0, of: .now)! }
            return library.app.greeting
        }
        #expect(greeting(10) == "Good morning")
        #expect(greeting(14) == "Good afternoon")
        #expect(library.app.saveName("आशा") == nil)
        #expect(greeting(19) == "Good evening, आशा" && greeting(2) == "Good evening, आशा")
        #expect(library.app.saveName("आशा", show: false) == nil)
        #expect(greeting(19) == "Good evening" && library.app.person.initials == nil && library.app.person.name == "आशा")
    }

    @Test func removingTheProfileKeepsEverythingElse() throws {
        let library = try TestLibrary()
        try library.done(try library.task("Essay"))
        #expect(library.app.saveName("Asha Rao") == nil)
        #expect(library.app.person.initials == "AR")
        #expect(library.app.removeName())
        #expect(library.app.person.name == nil && library.app.person.asked)
        #expect(library.app.state.tasks.map(\.title) == ["Essay"] && library.app.state.tasks[0].done)
    }

    @Test func firstStepsLeaveWhenTheyAreDoneOrHidden() throws {
        let library = try TestLibrary()
        #expect(library.app.firstSteps == ["template", "task", "block", "tracker", "goal"])
        try library.task("Essay")
        #expect(library.app.firstSteps == ["template", "block", "tracker", "goal"])
        library.app.hideSteps(["tracker"])
        #expect(library.app.firstSteps == ["template", "block", "goal"])
        library.app.hideSteps(library.app.firstSteps)
        #expect(library.app.firstSteps.isEmpty)
        for step in FirstStepLine.all { #expect(UIImage(systemName: step.icon) != nil, "\(step.icon)") }
    }

    @Test func reservingTimeOpensANewTaskWithWorkToday() throws {
        let library = try TestLibrary()
        library.reopen { Calendar.current.date(bySettingHour: 10, minute: 20, second: 0, of: .now)! }
        library.app.start("block")
        let form = library.app.creation(list: nil, parent: nil)
        #expect(library.app.isCapturing)
        #expect(form.task.work?.date == Dates.day(library.app.now) && form.task.work?.time == "11:00")
    }

    @Test func theExportHoldsTheNameOnlyWhenAsked() throws {
        let library = try TestLibrary()
        #expect(library.app.saveName("Asha") == nil)
        for (wanted, held) in [(false, false), (true, true)] {
            let data = try library.app.backup(includePrivate: false, includeProfile: wanted).data ?? ""
            #expect(try (BackupReceipt.read(library.app.store.inspectBackup(data: data)).includesProfile == true) == held)
        }
    }

    @Test func backNamesTheScreenUnderneath() throws {
        let app = try TestLibrary().app
        app.tab = .lists
        app.path = [.profile, .goals, .goal("a")]
        #expect(app.backTitle(.profile) == "Lists" && app.backTitle(.goals) == "Profile" && app.backTitle(.goal("a")) == "Goals")
        app.path = [.profile, .settings]
        #expect(app.backTitle(.settings) == "Profile")
        app.path = [.settings]
        #expect(app.backTitle(.settings) == "Lists")
    }
}
