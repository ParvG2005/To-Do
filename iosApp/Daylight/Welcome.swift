import SwiftUI

// The one question Daylight asks. It lies over the app on an ordinary open, and waits when something else was opened.

/// Whether iOS connected the app's window for a reminder, a link, a widget or a shortcut.
@MainActor enum Arrival {
    static var outside = false
    static func read(_ options: UIScene.ConnectionOptions) {
        outside = options.notificationResponse != nil || !options.urlContexts.isEmpty || !options.userActivities.isEmpty || options.shortcutItem != nil
    }
}

extension Planner {
    func readPerson() {
        let read = (try? JSONDecoder().decode(Person.self, from: Data(store.profile().utf8))) ?? Person()
        if read != person { person = read }
    }
    /// The app came to the front. An ordinary open asks for the name, once, when nothing else is waiting for an answer.
    func opened() {
        if Arrival.outside { Arrival.outside = false; visited = true }
        guard asksName, !person.asked, !visited, modal == nil, error == nil, toConfirm.isEmpty, finishing == nil, blockedAction == nil,
              !reminders.explain else { return }
        welcoming = true
    }
    /// Something was opened from outside. It goes first, also while the question is on screen.
    func visit() { visited = true; welcoming = false }
    /// The app went to the background, so the next open can be an ordinary one.
    func left() { visited = false }

    /// Saves the name, and with `show` whether it shows. Returns what is wrong with it, or nil.
    func saveName(_ name: String, show: Bool? = nil) -> String? {
        var fields: [String: Any] = ["name": name]
        fields["showName"] = show
        guard let data = try? JSONSerialization.data(withJSONObject: fields) else { return "Unable to save changes." }
        let reply = try? JSONDecoder().decode(Result.self, from: Data(store.saveProfile(profile: String(decoding: data, as: UTF8.self)).utf8))
        readPerson()
        guard reply?.ok == true else { return reply?.error ?? "Unable to save changes." }
        welcoming = false
        return nil
    }
    /// "Not now" is an answer too: the question never comes back. Profile takes a name at any time.
    func skipName() {
        _ = store.skipName()
        readPerson()
        welcoming = false
    }
    func removeName() -> Bool {
        guard save("Profile removed", { $0.removeProfile() }) != nil else { return false }
        readPerson()
        return true
    }
}

extension View {
    /// The question over the whole app. Nothing behind it can be reached while it is open.
    func welcomes() -> some View { modifier(Welcoming()) }
}
private struct Welcoming: ViewModifier {
    @Environment(Planner.self) private var model
    func body(content: Content) -> some View {
        content.accessibilityHidden(model.welcoming).allowsHitTesting(!model.welcoming)
            .overlay { if model.welcoming { WelcomeScreen().accessibilityElement(children: .contain).accessibilityAddTraits(.isModal).font(.bodyText()).foregroundStyle(Color.ink).tint(.blueInk) } }
    }
}

/// The field for a name, with what is wrong under it.
struct NameField: View {
    @Binding var name: String
    let problem: String?
    let hint: String
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Name").sectionText().accessibilityHidden(true)
            TextField("Name", text: $name, prompt: Text(""))
                .accessibilityLabel("Name")
                .textContentType(.nickname).textInputAutocapitalization(.words).autocorrectionDisabled().submitLabel(.done)
                .padding(.horizontal, 14).frame(minHeight: 50)
                .background(Color.sheet, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).stroke(problem == nil ? Color.line : .signal, lineWidth: 1).allowsHitTesting(false))
            Text(problem ?? hint).font(.type(.bodySm)).foregroundStyle(problem == nil ? Color.muted : .signal)
        }.onChange(of: problem) { if let problem { AccessibilityNotification.Announcement(problem).post() } }
    }
}

struct WelcomeScreen: View {
    @Environment(Planner.self) private var model
    @State private var name = ""
    @State private var problem: String?
    var body: some View {
        GeometryReader { area in
            // On a short screen, or above the keyboard, the space at the top goes first.
            let room = area.size.height
            HStack(alignment: .top, spacing: 0) {
                DayRail(now: model.now).padding(.vertical, 16).padding(.leading, 12).padding(.trailing, 17)
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        Text("What should we call you?").typeStyle(.headlineLg).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                        Text("A first name or nickname is enough. It stays on this device.").foregroundStyle(Color.muted)
                            .fixedSize(horizontal: false, vertical: true).padding(.top, 12).padding(.bottom, 28)
                        NameField(name: $name, problem: problem, hint: "You can change or remove this in Profile.")
                            .onChange(of: name) { problem = nil }.onSubmit(answer)
                        Spacer(minLength: 24)
                        Button(action: answer) { Text("Continue").fullButton() }
                        Button(action: model.skipName) {
                            Text("Not now").foregroundStyle(Color.muted).frame(maxWidth: .infinity, minHeight: 48).contentShape(Rectangle())
                        }.padding(.top, 4)
                    }.padding(.top, room > 640 ? 88 : 24).padding(.bottom, 16).frame(minHeight: room, alignment: .top)
                }.scrollBounceBehavior(.basedOnSize).padding(.trailing, 20)
            }.frame(maxWidth: 600).frame(maxWidth: .infinity)
        }.background(Color.paper.ignoresSafeArea())
    }
    private func answer() { problem = model.saveName(name) }
}

/// A day from dawn to dusk with a tick at the time it is now. Only a picture: nothing is said about it.
private struct DayRail: View {
    let now: Date
    var body: some View {
        GeometryReader { area in
            let clock = Calendar.current.dateComponents([.hour, .minute], from: now)
            // From 6 in the morning to 10 at night, kept off the round ends.
            let at = min(0.97, max(0.03, (Double(clock.hour ?? 0) + Double(clock.minute ?? 0) / 60 - 6) / 16))
            Capsule().fill(LinearGradient(colors: [.railDawn, .railDay, .railDusk], startPoint: .top, endPoint: .bottom))
                .overlay(Capsule().strokeBorder(Color.line, lineWidth: 0.5))
                .frame(width: 7).frame(maxWidth: .infinity)
            Capsule().fill(Color.ink).frame(width: 15, height: 2).position(x: 7.5, y: area.size.height * at)
        }.frame(width: 15).accessibilityHidden(true)
    }
}
