import Foundation
import Testing
import DaylightShared
@testable import Daylight

@MainActor struct AssistantTests {
    @Test func orbStaysAboveTheBarAndInsideTheViewport() {
        let size = CGSize(width: 390, height: 670)
        let actions = CGRect(x: 36, y: 450, width: 318, height: 112)
        let adjusted = AssistantSurface.center(x: 0.95, y: 0.76, in: size, avoiding: actions)
        #expect(!actions.insetBy(dx: -28, dy: -28).contains(adjusted))
        #expect(adjusted.y <= size.height - 40)
        #expect(AssistantSurface.center(x: 0.5, y: 0.5, in: size) == CGPoint(x: 195, y: 335))
        #expect(AssistantSurface.center(x: 0.9, y: 0.9, in: size, delta: CGSize(width: 500, height: 900))
                == CGPoint(x: 350, y: 630))
        #expect(AssistantSurface.center(x: 0, y: 0, in: size, delta: CGSize(width: -20, height: -30))
                == CGPoint(x: 40, y: 40))
    }

    @Test func restingOrbDocksBesideTheCapturePillNotOverTheRows() {
        #expect(AssistantSurface.isDocked(x: 1, y: 1))
        #expect(!AssistantSurface.isDocked(x: 1, y: 0.5))
        #expect(!AssistantSurface.isDocked(x: 0, y: 1))
        // 440 pt wide screen, 956 pt tall root, 160 pt bar whose pill sits 10...60 pt from the bar's top.
        let size = CGSize(width: 440, height: 956), bar: CGFloat = 160
        let pill = CGRect(x: 20, y: 10, width: 440 - 20 - AssistantSurface.dockInset, height: 50)
        let center = AssistantSurface.dockedCenter(in: size, barHeight: bar, pill: pill)
        let orb = CGRect(x: center.x - 28, y: center.y - 28, width: 56, height: 56)
        // In the pill's lane: below every row of the scroll area (which ends at the bar's top)...
        #expect(orb.minY >= size.height - bar)
        #expect(center.y == size.height - bar + pill.midY)
        // ...clear of the pill (and its mic), and inside the rows' 20 pt trailing margin.
        let pillOnScreen = pill.offsetBy(dx: 0, dy: size.height - bar)
        #expect(!orb.intersects(pillOnScreen))
        #expect(orb.maxX == size.width - 20)
    }

    @Test func localPreviewRestoresAndLapsesWithoutChangingLibrary() throws {
        let suite = "DaylightTests.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let pro = DaylightPro(defaults: defaults, arguments: [])
        #expect(!pro.available)
        pro.activate(.monthly)
        #if DEBUG
        #expect(pro.available)
        #expect(pro.plan == .monthly)
        pro.pause()
        #expect(!pro.available)
        let reopened = DaylightPro(defaults: defaults, arguments: [])
        #expect(!reopened.available)
        reopened.restore()
        #expect(reopened.available)
        reopened.lapse()
        reopened.restore()
        #expect(!reopened.available)
        #expect(reopened.plan == nil)
        reopened.activate(.yearly)
        defaults.set(Date.distantPast, forKey: "DaylightPro.demo.until")
        reopened.refresh()
        #expect(!reopened.available)
        #else
        #expect(!pro.available)
        #endif
    }

    #if DEBUG
    private func library(pro: DaylightPro) -> Planner {
        // The native driver owns its connection until deallocation. Let the test
        // sandbox reclaim the temporary database rather than unlinking a live file.
        let path = FileManager.default.temporaryDirectory.appending(path: "\(UUID()).sqlite")
        return Planner(path: path.path, pro: pro)
    }

    @Test func compactContextPreservesTheRequestedSeriesAndPreviewIsReadOnly() throws {
        let planner = library(pro: DaylightPro(arguments: ["-daylight-assistant-preview"]))
        let start = Dates.day(planner.now)
        let series = Daylight.RepeatRule(frequency: "weekly", startDate: start, interval: 2, times: ["08:15", "15:30"])
        try #require(planner.send("createTask", ["title": "Gallery rounds", "repeatRule": series.payload]))
        let id = try #require(planner.state.visible.first?.id)
        for index in 1...11 {
            try #require(planner.send("createTask", ["title": "Gallery opening checklist \(index)"]))
        }

        let request = "Pause “Gallery rounds”"
        let input = planner.store.assistantContext(request: request)
        let root = try #require(try JSONSerialization.jsonObject(with: Data(input.utf8)) as? [String: Any])
        let context = try #require(root["context"] as? [String: Any])
        let tasks = try #require(context["tasks"] as? [[String: Any]])
        #expect(tasks.compactMap { $0["id"] as? String } == [id])
        let observations = try #require(root["observations"] as? [String: Any])
        let events = try #require(observations["recurrence"] as? [[String: Any]])
        let event = try #require(events.first { $0["taskId"] as? String == id })
        let rule = try #require(event["rule"] as? [String: Any])
        #expect(rule["startDate"] as? String == start)
        #expect(rule["interval"] as? Int == 2)
        #expect(rule["times"] as? [String] == series.times)
        #expect(event["paused"] as? Bool == false)

        let response = """
        {"outcome":"propose","commands":[{"tool":"pauseSeries","arguments":{"id":"\(id)","paused":true}}],
        "requiresConfirmation":false,"message":""}
        """
        let raw = planner.store.assistantModelPreview(request: request, response: response, schemaVersion: 5)
        let proposal = try JSONDecoder().decode(AssistantProposal.self, from: Data(raw.utf8))
        #expect(proposal.canApply)
        planner.reload()
        #expect(planner.state.item(id)?.repeatRule?.paused(on: start) == false)
        planner.store.assistantCancel()
    }

    @Test func promptBudgetReservesTheAnswerAndNeverTokenizesPrivateRequests() throws {
        let planner = library(pro: DaylightPro(arguments: ["-daylight-assistant-preview"]))
        let store = planner.store
        let request = "Add Check the display rail"
        let raw = store.assistantModelMessages(request: request, responseTokens: 256) { _ in
            KotlinInt(int: 768)
        }
        let messages = try JSONDecoder().decode([[String: String]].self, from: Data(raw.utf8))
        #expect(messages.compactMap { $0["role"] } == ["system", "user"])
        let user = try #require(messages.last?["content"])
        #expect(user.contains(request))
        let tooLarge = store.assistantModelMessages(request: request, responseTokens: 256) { _ in
            KotlinInt(int: 769)
        }
        #expect(tooLarge == "[]")
        // An interactive unlock must never grant the model access, even without a privacy keyword.
        store.setUnlocked(unlocked: true)
        try #require(planner.send("createList", ["name": "Curator records", "isPrivate": true]))
        let denied = store.assistantModelMessages(request: "Show Curator records", responseTokens: 256) { _ in
            Issue.record("A blocked request reached the model tokenizer.")
            return KotlinInt(int: 1)
        }
        #expect(denied == "[]")
    }

    @Test func serverIsConfiguredOnlyWithABetaKeyAndAnHTTPAddress() {
        let url = "DaylightAssistantURL", key = "DaylightAssistantBetaKey"
        #expect(AssistantHost.configuration([:]) == nil)
        #expect(AssistantHost.configuration([url: "http://127.0.0.1:18793", key: ""]) == nil)
        #expect(AssistantHost.configuration([url: "http://127.0.0.1:18793", key: "$(DAYLIGHT_ASSISTANT_BETA_KEY)"]) == nil)
        #expect(AssistantHost.configuration([url: "127.0.0.1", key: "beta-key-0123456789"]) == nil)
        let config = AssistantHost.configuration([url: " https://assistant.example ", key: "beta-key-0123456789",
                                                  "CFBundleShortVersionString": "2.1"])
        #expect(config?.baseUrl == "https://assistant.example")
        #expect(config?.platform == "ios")
        #expect(config?.appVersion == "2.1")
    }

    @Test func unconfiguredServerAnswersOnThisDeviceAndKeepsThinkClosed() async {
        let planner = library(pro: DaylightPro(arguments: ["-daylight-assistant-preview"]))
        let host = AssistantHost(store: planner.store, info: [:])
        #expect(!host.configured)
        #expect(!host.needsNotice)
        #expect(host.tier == .flash)
        #expect(host.requestLimit == 300)
        #expect(!host.isAvailable(.think))
        host.select(.think)
        #expect(host.tier == .flash)
        let reply = await host.answer("Add Buy printer ink")
        #expect(reply.fromDevice)
        #expect(reply.notice == nil)
        #expect(reply.preview.contains("propose"))
        planner.store.assistantCancel()
    }

    @Test func noticeSettlesConsentAndAnUnreachableServerFallsBackWithANotice() async {
        let planner = library(pro: DaylightPro(arguments: ["-daylight-assistant-preview"]))
        // Port 9 (discard) is closed on the simulator host, so the request is refused at once.
        let host = AssistantHost(store: planner.store, info: ["DaylightAssistantURL": "http://127.0.0.1:9",
                                                              "DaylightAssistantBetaKey": "beta-key-0123456789"])
        #expect(host.configured)
        #expect(host.needsNotice)
        #expect(!host.consent)
        // Before consent nothing is sent: the device answers without the offline line.
        let local = await host.answer("Add Buy printer ink")
        #expect(local.fromDevice)
        #expect(local.notice == nil)
        host.setConsent(true)
        #expect(!host.needsNotice)
        #expect(planner.store.assistantServerConsent)
        #expect(planner.store.assistantServerNoticeShown)
        await host.refresh()
        #expect(!host.isAvailable(.think))
        let offline = await host.answer("Add Buy printer ink")
        #expect(offline.fromDevice)
        #expect(offline.notice == "Offline · handled on this device")
        #expect(offline.preview.contains("propose"))
        host.setConsent(false)
        #expect(!planner.store.assistantServerConsent)
        #expect(!host.needsNotice)
        planner.store.assistantCancel()
    }

    @Test func sessionShowsTheOfflineNoticeOnlyForDeviceFallbacks() async {
        let planner = library(pro: DaylightPro(arguments: ["-daylight-assistant-preview"]))
        let session = AssistantSession()
        await session.ask("Add Buy printer ink", model: planner)
        #expect(!session.working)
        #expect(session.notice == nil)
        #expect(session.proposal?.canApply == true)
        session.reset()
    }

    @Test func batchHasOneUndoAndTrashRequiresConfirmation() async throws {
        let pro = DaylightPro(arguments: ["-daylight-assistant-preview"])
        let planner = library(pro: pro)
        let session = AssistantSession()
        await session.ask("Add Buy printer ink and add Return library books", model: planner)
        #expect(session.proposal?.cards.count == 2)
        #expect(planner.state.visible.isEmpty)
        #expect(session.confirm(model: planner))
        #expect(planner.state.visible.count == 2)
        #expect(planner.send("undo"))
        #expect(planner.state.visible.isEmpty)
        #expect(planner.send("redo"))
        await session.ask("Delete Buy printer ink", model: planner)
        #expect(session.proposal?.needsReview == true)
        #expect(session.proposal?.actionLabel == "Delete 1 task")
        #expect(planner.state.visible.count == 2)
        session.reset()
        #expect(!session.confirm(model: planner))
        await session.ask("Delete Buy printer ink", model: planner)
        #expect(session.confirm(model: planner))
        #expect(planner.state.visible.map(\.title) == ["Return library books"])
        #expect(planner.send("undo"))
        #expect(planner.state.visible.count == 2)
    }

    @Test func previewCancelConfirmUndoRefusalAndLapse() async throws {
        let suite = "DaylightTests.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let pro = DaylightPro(defaults: defaults, arguments: [])
        let model = library(pro: pro)
        let session = AssistantSession()
        let request = "Add Buy printer ink"
        await session.ask(request, model: model)
        #expect(session.proposal == nil)
        pro.activate(.yearly)
        await session.ask(request, model: model)
        #expect(session.proposal?.canApply == true)
        #expect(model.state.visible.isEmpty)
        session.drop(0, model: model)
        #expect(!session.confirm(model: model))
        #expect(model.state.visible.isEmpty)
        await session.ask(request, model: model)
        #expect(session.confirm(model: model))
        #expect(!session.confirm(model: model))
        #expect(model.state.visible.count == 1)
        #expect(model.send("undo"))
        #expect(model.state.visible.isEmpty)
        await session.ask("What should I take for this headache?", model: model)
        #expect(session.proposal?.outcome == "refuse")
        #expect(!session.confirm(model: model))
        await session.ask(request, model: model)
        pro.lapse()
        #expect(!session.confirm(model: model))
        #expect(model.state.visible.isEmpty)
        #expect(model.send("createTask", ["title": "Free capture"]))
        #expect(model.state.visible.first?.title == "Free capture")
    }
    #endif
}
