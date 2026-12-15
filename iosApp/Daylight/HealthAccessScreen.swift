import SwiftUI

struct HealthAccessScreen:View {
    @Environment(Planner.self) var model
    @State private var selected:Tracker?
    var body:some View {
        let book = model.state.tracking
        let supported = book.active.filter { !$0.locked && ["period","water","sleep","fitness"].contains($0.starterKind ?? "") }
        ScrollView {
            VStack(alignment:.leading,spacing:20) {
                PageHeader(back:"Settings",title:"Apple Health")
                Text("Choose which trackers can read from or write to Apple Health. Turning off access keeps your existing entries in Daylight.").foregroundStyle(Color.muted)
                if !TrackHealth.available { Label("Apple Health is unavailable on this device.",systemImage:"info.circle").foregroundStyle(Color.muted) }
                Text("Trackers").sectionLabel()
                VStack(spacing:0) {
                    ForEach(supported) { tracker in
                        Button { selected = tracker } label: {
                            HStack {
                                Image(systemName:tracker.icon).foregroundStyle(tracker.tint).frame(width:24)
                                Text(tracker.name).foregroundStyle(Color.ink)
                                Spacer()
                                Text(tracker.healthRead ? (tracker.healthWrite ? "Read & write" : "Read") : tracker.healthWrite ? "Write" : "Off").foregroundStyle(Color.muted)
                                Image(systemName:"chevron.right")
                            }.padding(14)
                        }
                        if tracker.id != supported.last?.id { Divider() }
                    }
                    if book.active.contains(where:\.locked) {
                        Button { Task { await model.unlock() } } label: { Label("Unlock private trackers",systemImage:"lock").frame(maxWidth:.infinity,minHeight:52) }
                    }
                }.surface()
                if supported.isEmpty {
                    Text("Add a Water, Fitness, Sleep or Period tracker to connect it here.").foregroundStyle(Color.muted)
                    Button { model.modal = .trackStart } label: { Label("New tracker",systemImage:"plus").fullButton() }
                }
                Text("You can review permissions at any time in the Health app.").font(.bodyText(14)).foregroundStyle(Color.muted)
            }.padding(20)
        }.sheet(item:$selected) { TrackHealthSheet(original:$0) }
    }
}
