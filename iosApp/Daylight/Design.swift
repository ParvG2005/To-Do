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
    /// Undo toast (DESIGN Components): ink fill with paper text in Light; recessed #26272C with
    /// primary text and the 1 px #33353B outline in Dark.
    static let toast = adaptive(0x16181D,0x26272C)
    static let toastText = adaptive(0xF5F3EE,0xEDEBE6)
    static let toastOutline = Color(uiColor: UIColor { traits in
        traits.userInterfaceStyle == .dark ? UIColor(red:0x33/255.0,green:0x35/255.0,blue:0x3B/255.0,alpha:1) : .clear
    })
    /// Daylight Rail stops (DESIGN Color / Dark theme): dawn → day → dusk, night stops in Dark.
    static let railDawn = adaptive(0xDCE6F7,0x23324A)
    static let railDay = adaptive(0xFBFAF6,0x3A3B41)
    static let railDusk = adaptive(0xE7DDF2,0x33284A)
    static func folder(_ color: String) -> Color {
        switch color { case "moss": .moss; case "plum": .plum; case "slate": .muted; default: .blueInk }
    }
    /// DESIGN Tracker palette, light / dark. Rings, glyphs and fills only, never text.
    static let trackerBlue = adaptive(0x2740E8,0x8C9BFF)
    static let trackerMoss = adaptive(0x2A7353,0x6BC69B)
    static let trackerPlum = adaptive(0x7A4FB5,0xC3A2F2)
    static let trackerRose = adaptive(0xB0577F,0xE7A3C2)
    static let trackerTeal = adaptive(0x1F7A86,0x6CC7D3)
    static let trackerSlate = adaptive(0x4F5868,0xA4ADBD)
    static let trackerOlive = adaptive(0x6E7A2A,0xB9C66A)
    static func tracker(_ key: String) -> Color {
        switch key {
        case "moss": .trackerMoss
        case "purple", "plum": .trackerPlum
        case "rose": .trackerRose
        case "teal": .trackerTeal
        case "slate": .trackerSlate
        case "olive": .trackerOlive
        default: .trackerBlue
        }
    }
}

/// PostScript names of the bundled fonts (DaylightFontTests checks they resolve).
enum DaylightFonts {
    static let body = "AtkinsonHyperlegibleNext-Regular"
    static let bodySemibold = "AtkinsonHyperlegibleNext-Regular_SemiBold"
    static let headline = "BricolageGrotesque-96ptExtraBold_SemiBold"
    static let allNames = [body, bodySemibold, headline]
}

/// DESIGN Type scale. Sizes scale with Dynamic Type relative to the listed iOS text style.
enum TypeToken: CaseIterable {
    case headlineLg, headlineMd, headlineSm, titleLg, titleMd, bodyLg, bodyMd, bodySm, labelLg, labelMd, labelSm
    var size: CGFloat {
        switch self {
        case .headlineLg: 32; case .headlineMd: 24; case .headlineSm: 20; case .titleLg: 18; case .titleMd: 16
        case .bodyLg: 16; case .bodyMd: 15; case .bodySm: 13; case .labelLg: 14; case .labelMd: 12; case .labelSm: 11
        }
    }
    var lineHeight: CGFloat {
        switch self {
        case .headlineLg: 38; case .headlineMd: 30; case .headlineSm: 26; case .titleLg: 24; case .titleMd: 22
        case .bodyLg: 24; case .bodyMd: 22; case .bodySm: 18; case .labelLg: 18; case .labelMd: 16; case .labelSm: 14
        }
    }
    /// Tracking in em (DESIGN): negative for headlines, positive for small labels.
    var trackingEm: CGFloat {
        switch self {
        case .headlineLg: -0.02; case .headlineMd: -0.015; case .headlineSm: -0.01
        case .labelMd: 0.04; case .labelSm: 0.05
        default: 0
        }
    }
    var tracking: CGFloat { trackingEm * size }
    var semibold: Bool { ![.bodyLg, .bodyMd, .bodySm].contains(self) }
    var headline: Bool { [.headlineLg, .headlineMd, .headlineSm].contains(self) }
    var textStyle: Font.TextStyle {
        switch self {
        case .headlineLg: .largeTitle; case .headlineMd: .title2; case .headlineSm: .title3
        case .titleLg, .titleMd: .headline; case .bodyLg: .body; case .bodyMd: .subheadline
        case .bodySm: .footnote; case .labelLg: .callout; case .labelMd: .caption; case .labelSm: .caption2
        }
    }
    var font: Font {
        .custom(headline ? DaylightFonts.headline : semibold ? DaylightFonts.bodySemibold : DaylightFonts.body,
                size: size, relativeTo: textStyle)
    }
    /// The token whose size is nearest, preferring the given family.
    static func nearest(_ size: CGFloat, headline: Bool, bold: Bool) -> TypeToken {
        let pool = allCases.filter { $0.headline == headline && (headline || $0.semibold == bold) }
        return pool.min { abs($0.size - size) < abs($1.size - size) } ?? .bodyLg
    }
}
extension Font {
    static func type(_ token: TypeToken) -> Font { token.font }
    /// Body and label text; the Dynamic Type style follows the nearest DESIGN token.
    static func bodyText(_ size: CGFloat = 16, bold: Bool = false) -> Font {
        .custom(bold ? DaylightFonts.bodySemibold : DaylightFonts.body, size: size,
                relativeTo: TypeToken.nearest(size, headline: false, bold: bold).textStyle)
    }
    /// Headlines (Bricolage Grotesque, 600); the Dynamic Type style follows the nearest DESIGN token.
    static func head(_ size: CGFloat = 32) -> Font {
        .custom(DaylightFonts.headline, size: size, relativeTo: TypeToken.nearest(size, headline: true, bold: true).textStyle)
    }
}
extension View {
    func surface() -> some View {
        background(Color.sheet, in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(Color.line, lineWidth: 0.7).allowsHitTesting(false))
    }
    /// A sheet as high as its content needs, `room` points at the usual text size, or the whole screen.
    /// Not `.medium`: half the screen cuts it off on iPhone Duo opened out.
    func sheetRoom(_ room: CGFloat) -> some View { modifier(SheetRoom(room: ScaledMetric(wrappedValue: room))) }
    /// Applies a DESIGN type token: font, tracking and line height.
    func typeStyle(_ token: TypeToken) -> some View {
        font(token.font).tracking(token.tracking).lineSpacing(max(0, token.lineHeight - token.size * 1.2))
    }
    /// The heading above a group of rows. VoiceOver can move from one to the next.
    func sectionLabel() -> some View { sectionText().accessibilityAddTraits(.isHeader) }
    /// The same look for a count or caption that is not a heading itself.
    func sectionText() -> some View { typeStyle(.labelLg).foregroundStyle(Color.muted) }
    /// An icon that grows with the text size, up to half as big again.
    func iconFont(_ size: CGFloat, weight: Font.Weight = .regular) -> some View { modifier(IconFont(size: size, weight: weight)) }
    /// The quiet version of `fullButton`, for choices of equal weight.
    func tonalButton() -> some View {
        font(.type(.titleMd)).foregroundStyle(Color.blueInk).frame(maxWidth:.infinity,minHeight:48)
            .background(Color.wash,in: RoundedRectangle(cornerRadius:12)).contentShape(Rectangle())
    }
    func fullButton() -> some View {
        font(.type(.titleMd)).foregroundStyle(.white).frame(maxWidth:.infinity,minHeight:48)
            .background(Color.action,in: RoundedRectangle(cornerRadius:12)).contentShape(Rectangle())
    }
    func chip(active: Bool = false) -> some View {
        font(.type(.labelLg)).padding(.horizontal,12).padding(.vertical,7)
            .foregroundStyle(active ? Color.blueInk : Color.ink)
            .background(active ? Color.wash : Color.tray,in:Capsule())
    }
    /// Everything that sets a time follows Settings › Time format. Only the clock changes: dates stay as this device writes them.
    /// On the root, so sheets and every picker in them have it too.
    func clockFormat(_ setting: String) -> some View {
        var parts = Locale.Components(locale: .current)
        if setting != "system" { parts.hourCycle = setting == "24" ? .zeroToTwentyThree : .oneToTwelve }
        return environment(\.locale, setting == "system" ? .current : Locale(components: parts))
    }
    /// Paper behind the status bar, so scrolled content doesn't show through under the clock.
    func statusBarBackdrop() -> some View {
        safeAreaInset(edge: .top, spacing: 0) {
            Color.clear.frame(height: 0)
                .background(Color.paper.ignoresSafeArea(edges: .top).accessibilityHidden(true).allowsHitTesting(false))
        }
    }
    func privacyShield(_ phase: ScenePhase) -> some View {
        overlay {
            if phase != .active { Color.paper.ignoresSafeArea().overlay(Image(systemName:"sunrise").font(.largeTitle).foregroundStyle(Color.blueInk)) }
        }
    }
}
/// How much icons grow with the text size: never smaller than drawn, at most half as big again.
struct IconScale: DynamicProperty {
    @ScaledMetric(relativeTo: .body) private var hundred: CGFloat = 100
    init() {}
    var value: CGFloat { min(1.5, max(1, hundred / 100)) }
}
private struct IconFont: ViewModifier {
    private let scale = IconScale()
    let size: CGFloat
    let weight: Font.Weight
    init(size: CGFloat, weight: Font.Weight) { self.size = size; self.weight = weight }
    func body(content: Content) -> some View { content.font(.system(size: size * scale.value, weight: weight)) }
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
            Text(title).typeStyle(.headlineLg).foregroundStyle(Color.ink)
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
private struct SheetRoom: ViewModifier {
    @ScaledMetric var room: CGFloat
    init(room: ScaledMetric<CGFloat>) { _room = room }
    func body(content: Content) -> some View { content.presentationDetents([.height(room), .large]) }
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
            Text(title).typeStyle(.headlineMd)
            Text(message).font(.bodyText()).foregroundStyle(Color.muted).multilineTextAlignment(.center)
            Button(action:action) { Label(button,systemImage:"plus").padding(.horizontal,32).frame(minHeight:44).foregroundStyle(.white).background(Color.action,in:Capsule()) }
        }.frame(maxWidth:.infinity).padding(24)
    }
}

/// The app hides the system navigation bar and draws its own back button (BackBar), which also turns off
/// the edge-swipe back gesture. Re-enable it whenever there is a screen to go back to.
extension UINavigationController: @retroactive UIGestureRecognizerDelegate {
    override open func viewDidLoad() {
        super.viewDidLoad()
        interactivePopGestureRecognizer?.delegate = self
    }
    public func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        viewControllers.count > 1
    }
}
extension View {
    /// The number pad, but on iPad the keyboard that starts with its digits. There the pad is a popover that turns into a keyboard
    /// when a menu opens, which moves the sheet and closes the menu.
    func numberKeys(decimal: Bool) -> some View {
        keyboardType(UIDevice.current.userInterfaceIdiom == .pad ? .numbersAndPunctuation : decimal ? .decimalPad : .numberPad)
    }
}
