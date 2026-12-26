import Testing
@testable import AIGlances

struct WidgetIntentsTests {
    @Test func widgetIntentsCarryLogoColorIntoTheirConfig() {
        var square = SquareIntent()
        var bar = BarIntent()
        var list = ListIntent()
        #expect([square.config.logoColorMode, bar.config.logoColorMode, list.config.logoColorMode] == [.monochrome, .monochrome, .monochrome])
        square.logoColorMode = .colored
        bar.logoColorMode = .colored
        list.logoColorMode = .colored
        #expect([square.config.logoColorMode, bar.config.logoColorMode, list.config.logoColorMode] == [.colored, .colored, .colored])
    }
}
