import SwiftUI
import UniformTypeIdentifiers

extension UTType {
    static let daylightBackup = UTType(exportedAs:"com.parvg.daylight.archive", conformingTo:.archive)
}

struct BackupDocument: FileDocument {
    static let readableContentTypes: [UTType] = [.daylightBackup]
    let bytes: Data
    init(bytes:Data) { self.bytes = bytes }
    init(configuration:ReadConfiguration) throws {
        guard let bytes = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        self.bytes = bytes
    }
    func fileWrapper(configuration:WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents:bytes) }
}

struct BackupReceipt: Decodable {
    let ok: Bool
    let data, error, exportDate: String?
    let includesPrivate, includesProfile: Bool?
    let tasks, lists, trackers, entries, schemaVersion: Int?
    struct Failure: LocalizedError {
        let message: String
        var errorDescription: String? { message }
    }
    static func read(_ json:String) throws -> Self {
        let receipt = try JSONDecoder().decode(Self.self,from:Data(json.utf8))
        if !receipt.ok { throw Failure(message:receipt.error ?? "Daylight couldn’t read this backup.") }
        return receipt
    }
}

struct BackupScreen: View {
    @Environment(Planner.self) private var model
    @Environment(\.self) private var environment
    @AppStorage("lastSuccessfulExport") private var lastExport: Double = 0
    @State private var includePrivate = false
    @State private var includeName = false
    @State private var exporting = false
    @State private var importing = false
    @State private var document: BackupDocument?
    @State private var pending: String?
    @State private var receipt: BackupReceipt?
    @State private var confirm = false
    @State private var result: String?
    @State private var busy = false
    var body: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:28) {
                PageHeader(back:"Settings",title:"Data").foregroundStyle(Color.blueInk)
                group("Export",footer:"Saved as a .daylight file you can keep in Files or iCloud Drive.") {
                    Button { Task { await export() } } label: {
                        Label("Export all data",systemImage:"square.and.arrow.up").fullButton()
                    }.padding(16)
                    Divider()
                    Toggle(isOn:Binding(get:{ includePrivate },set:{ value in
                        if !value { includePrivate = false }
                        else { Task { includePrivate = await authorize() } }
                    })) {
                        HStack(alignment:.top,spacing:12) {
                            Image(systemName:"lock").foregroundStyle(Color.muted)
                            VStack(alignment:.leading,spacing:4) {
                                Text("Include private items")
                                Text(includePrivate ? "The saved file won’t be locked." : "Requires unlocking")
                                    .font(.bodyText(14)).foregroundStyle(Color.muted)
                            }
                        }
                    }.padding(16)
                    Divider()
                    if model.person.name != nil {
                        Toggle("Include your name",isOn:$includeName).padding(16)
                        Divider()
                    }
                    HStack {
                        Text("Last export")
                        Spacer()
                        Text(lastExport == 0 ? "Never" : Date(timeIntervalSince1970:lastExport).label("d MMM") + " at " + Dates.clock(Date(timeIntervalSince1970:lastExport), model.state.settings.timeFormat))
                            .font(.bodyText(14,bold:true)).foregroundStyle(Color.muted)
                    }.padding(16)
                }
                group("Restore") {
                    VStack(alignment:.leading,spacing:16) {
                        Label("Restore from file…",systemImage:"doc.text").font(.bodyText(16,bold:true))
                        HStack(alignment:.top,spacing:10) {
                            Image(systemName:"exclamationmark.triangle").foregroundStyle(Color.signal)
                            Text("Replaces everything on this device. This can’t be undone.").font(.bodyText(14)).foregroundStyle(Color.muted)
                        }
                        Button { importing = true } label: {
                            Text("Restore from file…").font(.bodyText(16,bold:true)).foregroundStyle(Color.signal)
                                .frame(maxWidth:.infinity,minHeight:46)
                                .overlay(RoundedRectangle(cornerRadius:9).stroke(Color.signal))
                        }
                    }.padding(16).frame(maxWidth:.infinity,alignment:.leading)
                }
                group("Trash",footer:"Items stay for 30 days.") {
                    Button { model.path.append(.trash) } label: {
                        HStack {
                            Label("Recently Deleted",systemImage:"trash")
                            Spacer()
                            Text("\(trashCount) \(trashCount == 1 ? "item" : "items")").font(.bodyText(14,bold:true)).foregroundStyle(Color.muted)
                            Image(systemName:"chevron.right").font(.footnote).foregroundStyle(Color.muted)
                        }.padding(16).contentShape(Rectangle())
                    }.foregroundStyle(Color.ink)
                }
            }.padding(.horizontal,20).padding(.bottom,32)
        }
        .background(Color.paper).disabled(busy).overlay { if busy { ProgressView() } }
        .onChange(of:model.lock.isUnlocked) { if !model.lock.isUnlocked { includePrivate = false } }
        .fileExporter(isPresented:$exporting,document:document,contentType:.daylightBackup,
                      defaultFilename:"Daylight \(Dates.day(model.now))") { outcome in
            defer { document = nil }
            do { _ = try outcome.get(); lastExport = model.now.timeIntervalSince1970 }
            catch { model.error = error.localizedDescription }
        }
        .onChange(of:exporting) { if !exporting { document = nil } }
        .fileImporter(isPresented:$importing,allowedContentTypes:[.daylightBackup]) { outcome in
            do {
                let url = try outcome.get()
                Task { await inspect(url) }
            } catch { model.error = error.localizedDescription }
        }
        .confirmationDialog("Replace all Daylight data?",isPresented:$confirm,titleVisibility:.visible) {
            Button("Replace all data",role:.destructive) { restore() }
            Button("Cancel",role:.cancel) { pending = nil; receipt = nil }
        } message: {
            Text("The backup contains \(receipt?.tasks ?? 0) tasks, \(receipt?.trackers ?? 0) trackers and \(receipt?.entries ?? 0) entries. All current data, including private items and undo history, will be replaced. This cannot be undone.")
        }
        .alert("Restore complete",isPresented:Binding(get:{ result != nil },set:{ if !$0 { result = nil } })) {
            Button("Done") { model.path = []; model.tab = .today }
        } message: { Text(result ?? "") }
        // Alerts are drawn by UIKit, which resolved the adaptive blue against the light palette and
        // left a dark "Done" on the dark alert. Pass the colour already resolved for this scheme.
        .tint(Color(Color.blueInk.resolve(in: environment)))
    }
    private var trashCount: Int {
        let state = model.state
        return state.lists.filter { $0.deletedAt != nil }.count + state.tasks.filter(\.trashRoot).count
            + state.tracking.trackers.filter { $0.deletedAt != nil }.count
            + state.tracking.entries.filter { $0.deletedAt != nil && state.tracking.item($0.trackerId)?.deletedAt == nil }.count
    }
    private func group<Content:View>(_ title:String,footer:String? = nil,@ViewBuilder content:()->Content) -> some View {
        VStack(alignment:.leading,spacing:9) {
            Text(title).sectionLabel().padding(.leading,4)
            VStack(spacing:0) { content() }.surface()
            if let footer { Text(footer).font(.bodyText(14)).foregroundStyle(Color.muted).padding(.horizontal,4) }
        }
    }
    private func authorize() async -> Bool {
        if await model.unlock() { return true }
        model.error = model.lock.message
        return false
    }
    private func export() async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        let privateRequested = includePrivate
        if privateRequested, !(await authorize()) { return }
        do {
            let receipt = try model.backup(includePrivate:privateRequested,includeProfile:includeName)
            guard let raw = receipt.data, let bytes = Data(base64Encoded:raw) else { throw CocoaError(.fileReadCorruptFile) }
            document = BackupDocument(bytes:bytes)
            exporting = true
        } catch { model.error = error.localizedDescription }
    }
    private func inspect(_ url:URL) async {
        busy = true
        defer { busy = false }
        do {
            let encoded = try await Task.detached(priority:.userInitiated) {
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                let data = try Data(contentsOf:url,options:.mappedIfSafe)
                guard data.count <= 128 * 1024 * 1024 else { throw CocoaError(.fileReadTooLarge) }
                return data.base64EncodedString()
            }.value
            receipt = try BackupReceipt.read(model.store.inspectBackup(data:encoded))
            pending = encoded
            confirm = true
        } catch { model.error = error.localizedDescription }
    }
    private func restore() {
        guard let pending else { return }
        defer { self.pending = nil; receipt = nil }
        do {
            _ = try BackupReceipt.read(model.store.restoreBackup(data:pending,confirmed:true))
            model.message = nil
            model.deselect()
            model.lock.lock()
            model.book.forget()
            model.reload()
            model.syncPrivacy()
            model.reminders.requestRefresh()
            model.updateSurfaces()
            result = model.reminders.unavailable ? "Your data is restored. Future reminders will be scheduled when notifications are allowed." : "Your data is restored. Future reminders are scheduled again."
        } catch { model.error = error.localizedDescription }
    }
}
