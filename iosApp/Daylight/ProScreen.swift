import SwiftUI

struct ProScreen: View {
    @Environment(Planner.self) private var model
    @State private var selection = ProPlan.yearly
    @State private var info: Info?
    @AppStorage("assistant.orb.hidden") private var hidden = false
    private var pro: DaylightPro { model.pro }

    private enum Info: String, Identifiable {
        case terms = "Terms", privacy = "Privacy"
        var id: String { rawValue }
        var text: String {
            switch self {
            case .terms: "This is a local preview. No payment, subscription or renewal will be made. Displayed prices are examples."
            case .privacy: "Requests are processed on this device. Daylight leaves Private lists and trackers out of assistant suggestions. There’s no cloud account or chat history."
            }
        }
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 24) {
                PageHeader(back: "Settings", title: "Daylight Pro")
                VStack(spacing: 14) {
                    AssistantOrb(size: 72).accessibilityHidden(true)
                    Text("Plan by asking").typeStyle(.headlineMd)
                    Text("Type or say what you need. Daylight shows the changes first and applies them only when you confirm.")
                        .font(.type(.bodyMd)).foregroundStyle(Color.muted)
                        .multilineTextAlignment(.center).lineSpacing(2).padding(.horizontal, 14)
                }
                VStack(spacing: 0) {
                    benefit("square.and.pencil", "Change tasks, plans and trackers in one sentence")
                    Divider()
                    benefit("eye", "Every change previewed, one tap to undo")
                    Divider()
                    benefit("lock", "Private lists and trackers are never sent to the assistant")
                }.surface()
                if pro.available { active }
                else { plans }
                if let notice = pro.notice {
                    Text(notice).font(.type(.bodySm)).foregroundStyle(Color.muted).multilineTextAlignment(.center)
                }
                HStack(spacing: 10) {
                    Button("Terms") { info = .terms }
                    Text("·")
                    Button("Privacy") { info = .privacy }
                }.font(.type(.bodySm)).foregroundStyle(Color.muted)
            }.padding(.horizontal, 20).padding(.bottom, 24)
        }
        .background(Color.paper).foregroundStyle(Color.ink)
        .alert(item: $info) { item in
            Alert(title: Text(item.rawValue), message: Text(item.text), dismissButton: .default(Text("Done")))
        }
    }

    private var plans: some View {
        VStack(spacing: 14) {
            HStack(alignment: .top, spacing: 12) {
                ForEach(ProPlan.allCases, id: \.self) { plan in
                    Button { selection = plan } label: {
                        VStack(alignment: .leading, spacing: 9) {
                            HStack {
                                Text(plan.name).font(.type(.titleLg))
                                Spacer(minLength: 0)
                                if selection == plan {
                                    Image(systemName: "checkmark.circle").foregroundStyle(Color.blueInk)
                                }
                            }
                            Text(plan.price).font(.type(.labelLg))
                            // Both cards keep the badge row so the prices line up; Monthly's stays invisible.
                            Text("Save 16%").font(.type(.labelSm))
                                .foregroundStyle(Color.moss).padding(.horizontal, 10).padding(.vertical, 3)
                                .background(Color.moss.opacity(0.14), in: Capsule())
                                .opacity(plan == .yearly ? 1 : 0).accessibilityHidden(plan != .yearly)
                        }.padding(16).frame(maxWidth: .infinity, minHeight: 118, alignment: .topLeading)
                            .background(Color.sheet, in: RoundedRectangle(cornerRadius: 12))
                            .overlay(RoundedRectangle(cornerRadius: 12)
                                .strokeBorder(selection == plan ? Color.blueInk : Color.line,
                                              lineWidth: selection == plan ? 2 : 1))
                    }.foregroundStyle(Color.ink).accessibilityAddTraits(selection == plan ? .isSelected : [])
                        .accessibilityIdentifier("Pro." + plan.rawValue)
                }
            }
            Text("Everything else in Daylight stays free.").font(.type(.bodySm)).foregroundStyle(Color.muted)
            Text(pro.demo ? "Local preview · No charge or renewal" : "Daylight Pro isn’t available yet.")
                .font(.type(.labelMd)).foregroundStyle(Color.muted)
            Button {
                pro.activate(selection)
            } label: {
                Text("Start Pro · \(selection.price)").font(.type(.titleMd)).foregroundStyle(.white)
                    .frame(maxWidth: .infinity, minHeight: 50).background(Color.action, in: Capsule())
            }.disabled(!pro.demo).accessibilityIdentifier("StartPro")
            Button("Restore Purchases") { pro.restore() }.font(.type(.labelLg))
                .foregroundStyle(Color.blueInk).frame(minHeight: 44).disabled(!pro.demo)
            Text("When subscriptions launch, plans will renew automatically until cancelled. Cancel anytime in your App Store subscriptions.")
                .font(.type(.bodySm)).foregroundStyle(Color.muted).multilineTextAlignment(.center)
        }
    }

    private var active: some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Pro preview · \(pro.plan?.name ?? "")").font(.type(.titleLg))
                if let until = pro.until {
                    Text("Preview ends \(until.formatted(date: .long, time: .omitted))")
                        .font(.type(.bodySm)).foregroundStyle(Color.muted)
                }
            }
            Toggle("Show Assistant orb", isOn: Binding(get: { !hidden }, set: { hidden = !$0 }))
            Text("Tap the orb on any tab to ask Daylight. Drag it to move it.")
                .font(.type(.bodySm)).foregroundStyle(Color.muted)
            Divider()
            VStack(alignment: .leading, spacing: 10) {
                Button("Pause preview") { pro.pause() }
                Button("Simulate subscription lapse") { pro.lapse() }
            }.buttonStyle(.bordered).tint(Color.blueInk).font(.type(.labelLg)).controlSize(.large)
        }.padding(16).surface()
    }

    private func benefit(_ symbol: String, _ title: LocalizedStringKey) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Image(systemName: symbol).frame(width: 20)
            Text(title).font(.type(.bodyMd)).frame(maxWidth: .infinity, alignment: .leading)
        }.padding(16)
    }
}
