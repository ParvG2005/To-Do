import SnapshotTesting
import SwiftUI
import XCTest
@testable import Daylight

/// Record on the same simulator runtime used for comparison. Set SNAPSHOT_TESTING_RECORD=all
/// in the test scheme, or touch DaylightTests/.record-snapshots for one run, then remove it.
/// The first run without references still checks rendering, theme changes and fixture integrity.
final class DaylightSnapshots: XCTestCase {
    private enum Scene: String, CaseIterable {
        case track, newTracker, editTracker, fitness, logSleep, sleep, cycle, excuses, health
        case planDay, planWeek, planMonth, planCustom, memory, capacity, repeatEditor, scheduling
        case permissionPrimer, reminderSettings, alertCoverage, alertEditor
        case firstLaunch, today, inbox, bulk, lists, folder, detail, privateLock, search
        case templates, archived, deleted, settings, backup, capture, newList, editTask, undo
    }

    @MainActor
    private func fixture(_ planner: Planner, scene: Scene) {
        planner.deselect()
        planner.path = []
        planner.tab = .today
        planner.message = nil
        if [.track,.newTracker,.editTracker,.fitness,.logSleep,.sleep,.cycle,.excuses,.health,.planDay,.planWeek,.planMonth,.planCustom,.memory].contains(scene) {
            planner.reload()
            planner.tab = scene == .memory ? .today : [.planDay,.planWeek,.planMonth,.planCustom].contains(scene) ? .plan : .track
            if scene == .memory { planner.path = [.settings,.memory] }
            if scene == .health { planner.path = [.settings,.healthAccess] }
            return
        }
        planner.state = LibraryState()
        planner.reminders.report = ReminderReport()
        planner.reminders.permission = .authorized
        planner.reminders.timeSensitive = true
        guard scene != .firstLaunch else { return }
        func item(_ id: String, _ title: String, list: String? = nil, parent: String? = nil,
                  due: Due? = nil, done: Bool = false, priority: String = "none",
                  total: Int = 1, completed: Int = 0, deleted: Bool = false) -> Item {
            Item(id: id, title: title, notes: "", priority: priority, links: [], tags: [],
                 listId: list, parentId: parent, order: 0, total: total, completed: done ? total : completed,
                 done: done, trashRoot: deleted, history: [],
                 deletedAt: deleted ? Int64(planner.now.timeIntervalSince1970 - 86400) * 1000 : nil, deadline: due)
        }
        planner.state.lists = [
            TaskFolder(id: "work", name: "Work", color: "blue", icon: "briefcase", isPrivate: false, archived: false, deletedAt: nil),
            TaskFolder(id: "personal", name: "Personal", color: "moss", icon: "house", isPrivate: false, archived: false, deletedAt: nil),
            TaskFolder(id: "private", name: "Personal notes", color: "plum", icon: "lock", isPrivate: true, archived: false, deletedAt: nil),
            TaskFolder(id: "archive", name: "Summer trip", color: "slate", icon: "airplane", isPrivate: false, archived: true, deletedAt: nil)
        ]
        planner.state.tasks = [
            item("ticket", "Book train tickets", due: Due(date: "2026-12-14"), priority: "high"),
            item("call", "Call Mum", due: Due(date: "2026-12-15", time: "15:00")),
            item("fruit", "Restock fruit"),
            item("deck", "Client presentation", list: "work", due: Due(date: "2026-12-15"), total: 3, completed: 1),
            item("photos", "Choose photos", list: "work", parent: "deck", done: true),
            item("slides", "Draft slides", list: "work", parent: "deck", total: 2),
            item("cover", "Cover slide", list: "work", parent: "slides"),
            item("chart", "Results chart", list: "work", parent: "slides"),
            item("prints", "Pick up prints", list: "personal", due: Due(date: "2026-12-15", time: "16:00")),
            item("old", "Review checklist", deleted: true)
        ]
        planner.state.templates = [Recipe(id: "packing", name: "Weekend trip", count: 8)]
        planner.state.privateCount = 2
        planner.state.canUndo = true
        planner.state.settings.timeFormat = "12"
        switch scene {
        case .planDay, .planWeek, .planMonth, .planCustom: planner.tab = .plan
        case .inbox, .bulk, .undo: planner.tab = .inbox
        case .lists, .folder, .privateLock, .templates, .archived: planner.tab = .lists
        default: break
        }
        switch scene {
        case .bulk:
            planner.selecting = true
            planner.selected = ["ticket", "fruit"]
        case .undo: planner.message = Planner.Message(text: "Task deleted", change: 1)
        case .folder: planner.path = [.folder("work")]
        case .detail: planner.path = [.item("deck")]
        case .privateLock: planner.path = [.folder("private")]
        case .search: planner.path = [.search]
        case .templates: planner.path = [.templates]
        case .archived: planner.path = [.archive]
        case .deleted: planner.path = [.trash]
        case .settings: planner.path = [.settings]
        case .backup: planner.path = [.settings, .backup]
        case .permissionPrimer: planner.reminders.permission = .notDetermined
        case .reminderSettings, .alertCoverage, .alertEditor:
            planner.path = [.settings, .notifications]
            planner.state.settings.alertDefaults.quiet = true
            planner.reminders.report = ReminderReport(scheduled: 60, coverage: "2026-12-31", beyond: ["call": ["first", "early"]])
            if let index = planner.state.tasks.firstIndex(where: { $0.id == "call" }) {
                planner.state.tasks[index].alerts = [TaskReminder(id: "first", anchor: "deadline"),
                                                    TaskReminder(id: "early", anchor: "deadline", daysBefore: 1)]
            }
        default: break
        }
    }

    // Render each destination directly. NavigationStack would otherwise launch the live
    // store listener and overwrite the fixed reference data before the snapshot.
    @MainActor @ViewBuilder
    private func content(_ scene: Scene, model: Planner) -> some View {
        switch scene {
        case .track: TrackScreen()
        case .newTracker: TrackStart()
        case .health: HealthAccessScreen()
        case .editTracker, .logSleep, .sleep, .fitness, .cycle, .excuses:
            let kind = scene == .cycle ? "period" : scene == .fitness ? "fitness" : "sleep"
            if let t = model.state.tracking.active.first(where:{ $0.starterKind == kind }) {
                switch scene {
                case .editTracker: TrackEdit(original:t)
                case .logSleep: TrackLog(context:LogContext(tracker:t,initialDate:model.now))
                case .excuses: TrackExcuses(id:t.id)
                default: TrackDetail(id:t.id)
                }
            }
        case .planDay: PlanScreen(period:.day)
        case .planWeek: PlanScreen(period:.week)
        case .planMonth: PlanScreen(period:.month)
        case .planCustom: PlanScreen(period:.custom)
        case .memory: MemoryScreen()
        case .capacity: CapacityScreen()
        case .repeatEditor: RepeatEditor(title:"Water plants",initial:nil,anchor:model.now) { _ in true }
        case .scheduling: BlockEditor(ids:["deck"])
        case .firstLaunch, .today: TodayScreen()
        case .inbox, .bulk, .undo: InboxScreen()
        case .lists: FoldersScreen()
        case .folder: FolderScreen(id: "work")
        case .privateLock: FolderScreen(id: "private")
        case .detail: DetailScreen(id: "deck")
        case .search: SearchScreen()
        case .templates: TemplatesScreen()
        case .archived: ArchiveScreen()
        case .deleted: TrashScreen()
        case .settings: PreferencesScreen()
        case .backup: BackupScreen()
        case .permissionPrimer: NotificationPrimer()
        case .reminderSettings: NotificationSettings()
        case .alertCoverage:
            if let task = model.state.item("call") { TaskReminders(item: task).padding() }
        case .alertEditor:
            if let task = model.state.item("call") { ReminderEditor(item: task, original: TaskReminder()) }
        case .capture: CaptureSheet(list: nil, parent: nil, mic: false)
        case .newList: FolderEditor(id: nil)
        case .editTask:
            if let task = model.state.item("deck") { EditItemSheet(item: task) }
        }
    }

    @MainActor
    func testDaylightScreens() throws {
        let date = try XCTUnwrap(Dates.format("yyyy-MM-dd HH:mm").date(from: "2026-12-15 10:00"))
        let workspace = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: workspace, withIntermediateDirectories: true)
        let model = Planner(path: workspace.appendingPathComponent("snapshots.sqlite").path, clock: { date })
        let populated = Planner(path:workspace.appendingPathComponent("populated.sqlite").path,clock:{date})
        populated.store.setUnlocked(unlocked:true)
        populated.reload()
        for kind in ["water","fitness","sleep","hobby","period","reading"] {
            let t = try XCTUnwrap(populated.state.tracking.starters.first { $0.starterKind == kind })
            XCTAssertTrue(populated.send("saveTracker",["tracker":t.payload]))
        }
        let water = try XCTUnwrap(populated.state.tracking.active.first { $0.starterKind == "water" })
        XCTAssertTrue(populated.send("logEntry",["trackerId":water.id,"values":[["fieldId":"amount","value":"5"]]]))
        for (title,time,minutes) in [("Results chart","10:00",60),("Lunch with Ana","13:00",30),("Draft slides","15:00",60)] {
            XCTAssertTrue(populated.send("createTask",["title":title,"block":["date":"2026-12-15","time":time,"durationMin":minutes]]))
        }
        XCTAssertTrue(populated.send("createTask",["title":"Book room for review"]))
        // Timeline parity (DESIGN): an overlapping block, a timed deadline pin, an overdue deadline
        // for the Month cell, and locked Private work drawn as untitled segments.
        XCTAssertTrue(populated.send("createTask",["title":"Team sync","block":["date":"2026-12-15","time":"10:30","durationMin":30]]))
        XCTAssertTrue(populated.send("createTask",["title":"Pick up prints","deadline":["date":"2026-12-15","time":"16:00"]]))
        XCTAssertTrue(populated.send("createTask",["title":"Renew passport","deadline":["date":"2026-12-14","time":"09:00"]]))
        XCTAssertTrue(populated.send("createList",["name":"Personal notes","isPrivate":true]))
        let vault = try XCTUnwrap(populated.state.folders.first { $0.isPrivate }?.id)
        XCTAssertTrue(populated.send("createTask",["title":"Therapy","listId":vault,"block":["date":"2026-12-15","time":"11:30","durationMin":45]]))
        XCTAssertTrue(populated.send("createTask",["title":"Gift order","listId":vault,"deadline":["date":"2026-12-15","time":"17:00"]]))
        populated.store.setUnlocked(unlocked:false)
        populated.reload()
        let source = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        let references = source.appendingPathComponent("__Snapshots__/DaylightSnapshots")
        let record = ProcessInfo.processInfo.environment["SNAPSHOT_TESTING_RECORD"] == "all"
            || FileManager.default.fileExists(atPath: source.appendingPathComponent(".record-snapshots").path)
        if record { try FileManager.default.createDirectory(at: references, withIntermediateDirectories: true) }

        for scene in Scene.allCases {
            let liveScenes: Set<Scene> = [.track,.newTracker,.editTracker,.fitness,.logSleep,.sleep,.cycle,.excuses,.health,.planDay,.planWeek,.planMonth,.planCustom,.memory]
            let model = liveScenes.contains(scene) ? populated : model
            fixture(model, scene: scene)
            var outputs = Set<Data>()
            for dark in [false, true] {
                for large in [false, true] {
                    try autoreleasepool {
                        let name = [scene.rawValue, dark ? "dark" : "light", large ? "AX5" : "standard"].joined(separator: "-")
                        let traits = UITraitCollection {
                            $0.displayScale = 2
                            $0.userInterfaceStyle = dark ? .dark : .light
                            $0.preferredContentSizeCategory = large ? .accessibilityExtraExtraExtraLarge : .large
                            $0.horizontalSizeClass = .compact
                            $0.verticalSizeClass = .regular
                        }
                        let view = content(scene, model: model)
                            .safeAreaInset(edge: .bottom, spacing: 0) {
                                if ![Scene.capture, .newList, .editTask, .newTracker, .editTracker, .logSleep, .permissionPrimer, .alertEditor, .alertCoverage].contains(scene) { BottomBar() }
                            }
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            .background(Color.paper.ignoresSafeArea())
                            .font(.bodyText()).foregroundStyle(Color.ink).tint(.blueInk)
                            .environment(model)
                            .environment(\.locale, Locale(identifier: "en_US"))
                            .environment(\.colorScheme, dark ? .dark : .light)
                            .environment(\.dynamicTypeSize, large ? .accessibility5 : .large)
                        let strategy = Snapshotting<AnyView, UIImage>.image(
                            layout: .fixed(width: 390, height: 844), traits: traits
                        )
                        var rendered: UIImage?
                        strategy.snapshot(AnyView(view)).run { rendered = $0 }
                        let image = try XCTUnwrap(rendered, name)
                        let png = try XCTUnwrap(image.pngData(), name)
                        XCTAssertEqual(image.size, CGSize(width: 390, height: 844), name)
                        XCTAssertGreaterThan(png.count, 10_000, "Unexpectedly empty render: \(name)")
                        outputs.insert(png)
                        if FileManager.default.fileExists(atPath:source.appendingPathComponent(".preview-renders").path), !large {
                            try png.write(to:workspace.deletingLastPathComponent().appendingPathComponent("preview-" + name + ".png"))
                        }
                        let baseline = references.appendingPathComponent("phase1.\(name).png")
                        if record {
                            try png.write(to: baseline, options: .atomic)
                        } else if FileManager.default.fileExists(atPath: references.path) {
                            assertSnapshot(of: image, as: .image(scale: 2), named: name, record: .never, testName: "phase1")
                        }
                    }
                }
            }
            XCTAssertEqual(outputs.count, 4, "\(scene.rawValue) must react to both appearance and Dynamic Type")
        }
    }
}

/// DESIGN.md: fonts are bundled and never substituted. Every PostScript name the app and
/// widgets ask for must resolve, or SwiftUI silently falls back to the system font.
final class DaylightFontTests: XCTestCase {
    func testBundledFontsResolve() {
        for name in DaylightFonts.allNames {
            let font = UIFont(name: name, size: 16)
            XCTAssertNotNil(font, "Bundled font \(name) does not resolve")
            XCTAssertFalse(font?.familyName.hasPrefix(".SF") ?? true, "\(name) fell back to the system font")
        }
    }
}
