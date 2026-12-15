import SwiftUI

extension Color {
    private static func adaptive(_ light: Int, _ dark: Int) -> Color {
        Color(uiColor: UIColor { traits in
            let c = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(red: CGFloat(c >> 16)/255, green: CGFloat(c >> 8 & 255)/255, blue: CGFloat(c & 255)/255, alpha: 1)
        })
    }
    static let paper = adaptive(0xF5F3EE,0x141518)
    static let sheet = adaptive(0xFFFFFF,0x1D1E22)
    static let tray = adaptive(0xECE9E2,0x26272C)
    static let ink = adaptive(0x16181D,0xEDEBE6)
    static let muted = adaptive(0x5B606B,0xA4A7AF)
    static let blueInk = adaptive(0x2740E8,0x8C9BFF)
    static let action = adaptive(0x2740E8,0x3D55F0)
    static let wash = adaptive(0xE6E9FD,0x23284A)
    static let signal = adaptive(0xBD2D27,0xFF8A80)
    static let line = adaptive(0xDAD6CD,0x33353B)
    static let moss = adaptive(0x2A7353,0x6BC69B)
    static let plum = adaptive(0x7A4FB5,0xC3A2F2)
    static let toast = adaptive(0x16181D,0x26272C)
    static func folder(_ color: String) -> Color {
        switch color { case "moss": .moss; case "plum": .plum; case "slate": .muted; default: .blueInk }
    }
}
extension Font {
    static func bodyText(_ size: CGFloat = 16, bold: Bool = false) -> Font {
        .custom(bold ? "AtkinsonHyperlegibleNext-Regular_SemiBold" : "AtkinsonHyperlegibleNext-Regular",
                size: size, relativeTo: size <= 12 ? .caption : size <= 14 ? .footnote : size >= 18 ? .headline : .body)
    }
    static func head(_ size: CGFloat = 32) -> Font {
        .custom("BricolageGrotesque-96ptExtraBold_SemiBold", size: size,
                relativeTo: size >= 30 ? .largeTitle : size >= 24 ? .title2 : .title3)
    }
}
extension View {
    func surface() -> some View {
        background(Color.sheet, in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(Color.line, lineWidth: 0.7).allowsHitTesting(false))
    }
    func sectionLabel() -> some View {
        font(.bodyText(12,bold:true)).tracking(0.5).textCase(.uppercase).foregroundStyle(Color.muted)
    }
    func fullButton() -> some View {
        font(.bodyText(16,bold:true)).foregroundStyle(.white).frame(maxWidth:.infinity,minHeight:48)
            .background(Color.action,in: RoundedRectangle(cornerRadius:12)).contentShape(Rectangle())
    }
    func chip(active: Bool = false) -> some View {
        font(.bodyText(14,bold:true)).padding(.horizontal,12).padding(.vertical,7)
            .foregroundStyle(active ? Color.blueInk : Color.ink)
            .background(active ? Color.wash : Color.tray,in:Capsule())
    }
    func privacyShield(_ phase: ScenePhase) -> some View {
        overlay {
            if phase != .active { Color.paper.ignoresSafeArea().overlay(Image(systemName:"sunrise").font(.largeTitle).foregroundStyle(Color.blueInk)) }
        }
    }
}
struct PageHeader: View {
    @Environment(\.dismiss) var dismiss
    var back: String
    var title: String
    var body: some View {
        VStack(alignment:.leading,spacing:10) {
            Button { dismiss() } label: {
                HStack(spacing:4) { Image(systemName:"chevron.left"); Text(back) }.frame(minHeight:44)
            }
            Text(title).font(.head()).tracking(-0.6).foregroundStyle(Color.ink)
        }.frame(maxWidth:.infinity,alignment:.leading)
    }
}
struct NavBack: View {
    @Environment(\.dismiss) var dismiss
    var title: String
    var body: some View {
        Button { dismiss() } label: { HStack(spacing:5) { Image(systemName:"chevron.left"); Text(title) }.frame(minHeight:44) }
    }
}
struct NoTasks: View {
    var icon: String
    var title: String
    var message: String
    var button: String
    var action: () -> Void
    var body: some View {
        VStack(spacing:14) {
            Image(systemName:icon).font(.system(size:28)).frame(width:68,height:68).foregroundStyle(Color.blueInk).background(Color.wash,in:Circle())
            Text(title).font(.head(24))
            Text(message).font(.bodyText()).foregroundStyle(Color.muted).multilineTextAlignment(.center)
            Button(action:action) { Label(button,systemImage:"plus").padding(.horizontal,32).frame(minHeight:44).foregroundStyle(.white).background(Color.action,in:Capsule()) }
        }.frame(maxWidth:.infinity).padding(24)
    }
}
