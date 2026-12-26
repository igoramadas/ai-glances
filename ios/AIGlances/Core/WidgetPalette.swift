import Foundation

struct RGB: Equatable, Sendable {
    var red: Double
    var green: Double
    var blue: Double
    var alpha = 1.0

    static let white = RGB(0xFFFFFF)
    static let black = RGB(0x000000)

    init(_ hex: Int, alpha: Double = 1) {
        red = Double(hex >> 16 & 0xff) / 255
        green = Double(hex >> 8 & 0xff) / 255
        blue = Double(hex & 0xff) / 255
        self.alpha = alpha
    }

    func opacity(_ alpha: Double) -> RGB {
        var color = self
        color.alpha = alpha
        return color
    }

    /// This color painted over an opaque one.
    func over(_ below: RGB) -> RGB {
        var color = self
        color.red = red * alpha + below.red * (1 - alpha)
        color.green = green * alpha + below.green * (1 - alpha)
        color.blue = blue * alpha + below.blue * (1 - alpha)
        color.alpha = 1
        return color
    }

    /// The WCAG contrast ratio of this color as text or a shape on an opaque background.
    func contrast(on background: RGB) -> Double {
        let (a, b) = (over(background).luminance, background.luminance)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    private var luminance: Double {
        func linear(_ value: Double) -> Double { value <= 0.04045 ? value / 12.92 : pow((value + 0.055) / 1.055, 2.4) }
        return 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
    }
}

/// The colors of a widget. iOS never lets the wallpaper through a background that an app draws, so "transparency" fades the
/// background color into the system's own widget color. In exchange, the text can always be made readable.
struct WidgetPalette: Equatable, Sendable {
    static let high = 80.0
    static let critical = 95.0

    var fill: RGB
    /// How much white the light on a Glass widget adds at its top.
    var sheen: Double
    var text: RGB
    var textSecondary: RGB
    var accent: RGB
    var track: RGB
    var onTrack: RGB
    var high: RGB
    var critical: RGB
    private var monochrome = false
    private let barColorMode: BarColorMode
    private let logoColorMode: LogoColorMode
    private let providerColors: [ProviderId: Int]
    private let minimumProviderContrast: Double

    func level(_ percent: Double) -> RGB { percent >= Self.critical ? critical : percent >= Self.high ? high : accent }

    func logoColors(_ info: ProviderInfo) -> (tint: RGB, background: RGB) {
        guard logoColorMode == .colored else { return (onTrack, track) }
        let tint = RGB(info.defaultColor)
        let background: RGB = tint.contrast(on: .white) >= tint.contrast(on: .black) ? .white : .black
        return (tint, background)
    }

    func barColor(_ percent: Double, provider: ProviderId) -> RGB {
        if monochrome { return .white }
        let top = RGB.white.opacity(sheen).over(fill)
        if barColorMode == .provider {
            let color = RGB(providerColors[provider] ?? ProviderInfo[provider].defaultColor)
            return min(color.contrast(on: fill), color.contrast(on: top)) >= minimumProviderContrast ? color : text
        }
        let onDark = text.red > 0.5
        let base: RGB = switch percent {
        case 90...: RGB(onDark ? 0xFFB4AB : 0xB3151C)
        case 75..<90: RGB(onDark ? 0xFFC285 : 0x8A4600)
        case 50..<75: RGB(onDark ? 0xEBD16F : 0x775B00)
        default: RGB(onDark ? 0x91D9A2 : 0x237244)
        }
        for step in 0..<10 {
            let candidate = text.opacity(Double(step) / 10).over(base)
            if min(candidate.contrast(on: fill), candidate.contrast(on: top)) >= 4.5 { return candidate }
        }
        return text
    }

    init(_ config: WidgetConfig, dark: Bool, providerColors: [ProviderId: Int] = [:]) {
        barColorMode = config.barColorMode
        logoColorMode = config.logoColorMode
        self.providerColors = providerColors
        minimumProviderContrast = config.kind == .square && config.style == .number ? 4.5 : 3
        let isGlass = config.theme == .glass
        let system = dark ? RGB(0x1C1C1E) : .white
        let color = config.background.map { RGB($0) } ?? (isGlass ? RGB(dark ? 0x101014 : 0xE9EFF7) : RGB(dark ? 0x0E1513 : 0xF0F7F4))
        fill = color.opacity(1 - Double(config.effectiveTransparency) / 100).over(system)
        sheen = isGlass ? 0.14 : 0
        if config.background == nil {
            if isGlass {
                text = dark ? .white : RGB(0x0B0B0F)
                textSecondary = text.opacity(dark ? 0.9 : 0.85)
                accent = RGB(dark ? 0x9CCBFF : 0x0A4FB8)
                track = text.opacity(dark ? 0.25 : 0.16)
                onTrack = text
            } else {
                text = RGB(dark ? 0xDDE4E1 : 0x161D1B)
                textSecondary = RGB(dark ? 0xBEC9C5 : 0x3F4946)
                accent = RGB(dark ? 0x82D5C8 : 0x006A60)
                track = RGB(dark ? 0x334B47 : 0xCCE8E1)
                onTrack = RGB(dark ? 0xCCE8E1 : 0x06201C)
            }
            high = RGB(dark ? 0xFFC285 : 0x8A4600)
            critical = RGB(dark ? 0xFFB4AB : 0xB3151C)
        } else {
            // Black or white, whichever reads better on the color that is really there. A faded color can be so much in
            // the middle that little else reads well on it.
            let fill = fill
            let onDark = RGB.white.contrast(on: fill) >= RGB.black.contrast(on: fill)
            let text = onDark ? RGB.white : .black
            if onDark && text.contrast(on: RGB.white.opacity(sheen).over(fill)) < 4.5 { sheen = 0 }
            let top = RGB.white.opacity(sheen).over(fill)
            func readable(_ color: RGB, _ minimum: Double) -> RGB {
                min(color.contrast(on: fill), color.contrast(on: top)) >= minimum ? color : text
            }
            self.text = text
            textSecondary = readable(text.opacity(0.85), 4.5)
            accent = text
            track = text.opacity(0.22)
            onTrack = text
            high = readable(RGB(onDark ? 0xFFC285 : 0x6B3600), 3)
            critical = readable(RGB(onDark ? 0xFFB4AB : 0x8C0009), 3)
        }
    }

    /// For places where iOS removes the background and colors the widget itself. It keeps only how opaque each part is.
    static let system: WidgetPalette = {
        var palette = WidgetPalette(WidgetConfig(kind: .square, theme: .glass), dark: true)
        palette.monochrome = true
        palette.text = .white
        palette.textSecondary = .white.opacity(0.8)
        palette.accent = .white
        palette.track = .white.opacity(0.25)
        palette.onTrack = .white
        palette.high = .white
        palette.critical = .white
        return palette
    }()
}
