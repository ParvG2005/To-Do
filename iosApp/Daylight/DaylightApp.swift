import SwiftUI
import DaylightShared

@main struct DaylightApp: App {
    var body: some Scene {
        WindowGroup { FoundationView() }
    }
}

struct FoundationView: View {
    var body: some View {
        ZStack {
            Color.paper.ignoresSafeArea()
            Label("Daylight", systemImage: "sunrise").font(.head()).foregroundStyle(Color.blueInk)
        }
    }
}
