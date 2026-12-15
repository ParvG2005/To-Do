import SwiftUI
import UniformTypeIdentifiers
import WidgetKit
import class DaylightShared.FactoryKt
import class DaylightShared.DaylightStore

final class ShareViewController: UIViewController {
    override func viewDidLoad() {
        super.viewDidLoad()
        preferredContentSize = CGSize(width: 480, height: 440)
        let host = UIHostingController(rootView: ShareSheet(context: extensionContext))
        addChild(host)
        host.view.frame = view.bounds
        host.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(host.view)
        host.didMove(toParent:self)
    }
}

private struct ShareSheet: View {
    let context: NSExtensionContext?
    @State private var store: DaylightStore?
    @State private var input = SharePayload()
    @State private var title = ""
    @State private var folders = [SharePayload.Folder]()
    @State private var selected: String?
    @State private var error: String?
    @State private var saving = false
    @State private var scheme: ColorScheme?
    @FocusState private var focused: Bool

    var body: some View {
        ScrollView {
            VStack(spacing:14) {
                Capsule().fill(Color.line).frame(width:38,height:4)
                HStack {
                    Button("Cancel") { context?.cancelRequest(withError:CocoaError(.userCancelled)) }.disabled(saving)
                    Spacer()
                    Text("Add to Daylight").font(.head(19)).foregroundStyle(Color.ink)
                    Spacer()
                    Button("Add") { Task { await save() } }.font(.bodyText(16,bold:true))
                        .disabled(store == nil || saving || title.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty)
                }.frame(minHeight:52)
                TextField("Task title", text:$title, axis:.vertical).lineLimit(1...5)
                    .focused($focused).padding(16).surface().foregroundStyle(Color.ink)
                VStack(spacing:0) {
                    if let url = input.link {
                        HStack(spacing:12) {
                            Image(systemName:"link")
                            VStack(alignment:.leading,spacing:3) {
                                Text(url.absoluteString).foregroundStyle(Color.blueInk).lineLimit(2)
                                Text("Link in notes").font(.bodyText(14))
                            }
                            Spacer()
                        }.padding(16).foregroundStyle(Color.muted)
                        Divider()
                    }
                    HStack {
                        Label("List",systemImage:"tray").foregroundStyle(Color.ink)
                        Spacer()
                        Picker("List", selection:$selected) {
                            Text("Inbox").tag(String?.none)
                            ForEach(folders) { Text($0.name).tag(Optional($0.id)) }
                        }.labelsHidden().tint(.muted)
                    }.padding(.horizontal,16).frame(minHeight:50)
                }.surface()
                Text("Add a date in the title, like “tomorrow 3 PM”.").font(.bodyText(14)).foregroundStyle(Color.muted)
                    .frame(maxWidth:.infinity,alignment:.leading)
                if let error { Text(error).foregroundStyle(Color.signal) }
                if saving { ProgressView("Adding task…") }
            }.padding(.horizontal,20).padding(.vertical,10)
        }.font(.bodyText()).background(Color.paper.ignoresSafeArea()).tint(.blueInk)
            .preferredColorScheme(scheme).task { await load() }
    }

    private func load() async {
        guard let group = Bundle.main.object(forInfoDictionaryKey:"DaylightGroup") as? String,
              let folder = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier:group) else {
            error = "Daylight’s shared storage is unavailable. Open the app and try again."
            return
        }
        var payload = SharePayload()
        for case let item as NSExtensionItem in context?.inputItems ?? [] {
            if let text = item.attributedContentText?.string { payload.add(text:text) }
            for provider in item.attachments ?? [] {
                for type in [UTType.url, .plainText] where provider.hasItemConformingToTypeIdentifier(type.identifier) {
                    let value: String? = await withCheckedContinuation { continuation in
                        provider.loadItem(forTypeIdentifier:type.identifier,options:nil) { item, _ in
                            if let url = item as? URL { continuation.resume(returning:url.absoluteString) }
                            else if let data = item as? Data { continuation.resume(returning:String(data:data,encoding:.utf8)) }
                            else { continuation.resume(returning:item as? String) }
                        }
                    }
                    if let value { payload.add(text:value) }
                }
                if payload.text.isEmpty, let name = provider.suggestedName { payload.add(text:name) }
            }
        }
        input = payload
        if title.isEmpty { title = payload.title }
        let db = FactoryKt.openStore(path:folder.appending(path:"Daylight.sqlite").path)
        do {
            folders = try SharePayload.choices(db)
            let state = try JSONSerialization.jsonObject(with:Data(db.snapshot().utf8)) as? [String:Any]
            let theme = (state?["settings"] as? [String:Any])?["appearance"] as? String
            scheme = theme == "dark" ? .dark : theme == "light" ? .light : nil
            store = db
            focused = true
        } catch { self.error = error.localizedDescription }
    }

    private func save() async {
        guard let store, !saving else { return }
        saving = true
        do {
            try input.save(title:title,list:selected,store:store)
            WidgetCenter.shared.reloadAllTimelines()
            await SurfaceReminders.refresh(store:store)
            context?.completeRequest(returningItems:[])
        } catch { self.error = error.localizedDescription; saving = false }
    }
}
