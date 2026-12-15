import Foundation
import Testing
@testable import Daylight

@MainActor struct ReleaseSurfaceTests {
    private func library() throws -> Planner {
        let url = FileManager.default.temporaryDirectory.appending(path:UUID().uuidString)
        try FileManager.default.createDirectory(at:url,withIntermediateDirectories:true)
        return Planner(path:url.appending(path:"Release.sqlite").path)
    }

    @Test func sharedTextAndLinkBecomeOneUndoableTask() throws {
        let model = try library()
        #expect(model.send("createList",["name":"Reading","color":"blue","isPrivate":false]))
        let folder = try #require(SharePayload.choices(model.store).first)
        var input = SharePayload()
        input.add(text:"https://example.org/planning")
        #expect(input.title == "example.org")
        input.add(text:"Read article tomorrow 3 PM")
        try input.save(title:input.title,list:folder.id,store:model.store)
        model.reload()
        let item = try #require(model.state.visible.first)
        #expect(item.title == "Read article")
        #expect(item.notes == "https://example.org/planning")
        #expect(item.listId == folder.id)
        #expect(item.deadline?.date == Dates.day(model.now.daysLater(1)))
        #expect(item.deadline?.time == "15:00")
        #expect(model.send("undo"))
        #expect(model.state.visible.isEmpty)
        #expect(model.send("editList",["id":folder.id,"archived":true]))
        #expect(throws:SharePayload.Failure.self) { try input.save(title:"Read",list:folder.id,store:model.store) }
    }

    @Test func spotlightRoutesRevalidatePrivacyAndKeyboardCompletion() throws {
        let model = try library()
        #expect(model.send("createList",["name":"Reading","color":"blue"]))
        let folder = try #require(model.state.folders.first)
        #expect(model.send("createTask",["title":"Review","listId":folder.id,"notes":"Never index these notes"]))
        let item = try #require(model.state.visible.first)
        let indexed = SearchRecord.publicItems(model.state)
        #expect(Set(indexed.map(\.title)) == ["Reading","Review"])
        let url = try #require(URL(string:"daylight://task/\(item.id)"))
        model.openSurface(url)
        #expect(model.path == [.item(item.id)])
        model.keyboardComplete()
        #expect(model.state.item(item.id)?.done == true)
        #expect(model.send("undo"))
        #expect(model.state.item(item.id)?.done == false)
        model.store.setUnlocked(unlocked:true)
        #expect(model.send("editList",["id":folder.id,"isPrivate":true]))
        model.path = []
        #expect(SearchRecord.publicItems(model.state).isEmpty)
        #expect(try SharePayload.choices(model.store).isEmpty)
        model.openSurface(url)
        #expect(model.path.isEmpty)
        model.openSurface(try #require(URL(string:"daylight://search")))
        #expect(model.path == [.search])
        model.openSurface(try #require(URL(string:"daylight://capture")))
        guard case .capture(nil,nil,false) = model.modal else { Issue.record("Missing capture sheet"); return }
    }

    @Test func archiveBridgeConfirmsBeforeReplacement() throws {
        let original = try library()
        #expect(original.send("createTask",["title":"Read","steps":["One","Two"]]))
        let reply = try BackupReceipt.read(original.store.exportBackup(includePrivate:false,appVersion:"1.0"))
        let encoded = try #require(reply.data)
        let file = BackupDocument(bytes:try #require(Data(base64Encoded:encoded)))
        #expect(file.bytes.starts(with:[0x50,0x4b,0x03,0x04]))
        let replacement = try library()
        #expect(replacement.send("createTask",["title":"Previous data"]))
        let inspect = try BackupReceipt.read(replacement.store.inspectBackup(data:encoded))
        #expect(inspect.tasks == 3)
        #expect(throws:BackupReceipt.Failure.self) {
            _ = try BackupReceipt.read(replacement.store.restoreBackup(data:encoded,confirmed:false))
        }
        replacement.reload()
        #expect(replacement.state.tasks.first?.title == "Previous data")
        _ = try BackupReceipt.read(replacement.store.restoreBackup(data:encoded,confirmed:true))
        replacement.syncPrivacy()
        let root = try #require(replacement.state.roots(nil).first)
        #expect(root.title == "Read")
        #expect(replacement.state.children(root.id).map(\.title) == ["One","Two"])
        #expect(!replacement.state.canUndo)
    }
}
