import SwiftUI

/// A line in a list that opens something.
struct Row<Icon: View>: View {
    private let title: String
    private let detail: String
    private let isProblem: Bool
    private let icon: Icon
    private let action: () -> Void

    init(_ title: String, _ detail: String, isProblem: Bool = false, @ViewBuilder icon: () -> Icon, action: @escaping () -> Void) {
        self.title = title
        self.detail = detail
        self.isProblem = isProblem
        self.icon = icon()
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                icon.accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).foregroundStyle(.primary)
                    if !detail.isEmpty {
                        Text(detail).font(.subheadline).foregroundStyle(isProblem ? AnyShapeStyle(Color.problem) : AnyShapeStyle(.secondary))
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }
}

struct Glyph<Content: View>: View {
    var isActive = true
    @ViewBuilder var content: Content

    var body: some View {
        content
            .foregroundStyle(isActive ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
            .frame(width: 36, height: 36)
            .background(isActive ? AnyShapeStyle(.tint.opacity(0.15)) : AnyShapeStyle(.quaternary), in: .circle)
            .accessibilityHidden(true)
    }
}

/// Stands in for a provider's logo, which is a trademark.
struct Monogram: View {
    var info: ProviderInfo
    var isActive = true

    var body: some View {
        Glyph(isActive: isActive) { Text(info.monogram).font(.system(size: 14, weight: .semibold)) }
    }
}

/// The icon, name and one line at the top of a sheet.
struct SheetHeader<Icon: View>: View {
    var title: String
    var subtitle: String
    @ViewBuilder var icon: Icon

    var body: some View {
        HStack(spacing: 12) {
            icon
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.headline).accessibilityAddTraits(.isHeader)
                Text(subtitle).font(.subheadline).foregroundStyle(.secondary)
            }
        }
    }
}

struct ProblemText: View {
    var text: String

    init(_ text: String) { self.text = text }

    var body: some View {
        Label(text, systemImage: "exclamationmark.triangle.fill").font(.subheadline).foregroundStyle(Color.problem)
    }
}

/// One limit in the app: its name, how much is used, a bar, and when it resets.
struct MeterRow: View {
    @Environment(\.colorScheme) private var colorScheme

    var meter: Meter

    var body: some View {
        let formats = Formats()
        let palette = WidgetPalette(WidgetConfig(kind: .bar), dark: colorScheme == .dark)
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline) {
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) { texts(formats) }
                    VStack(alignment: .leading) { texts(formats) }
                }
                Spacer(minLength: 8)
                Text(formats.value(meter)).fontWeight(.semibold)
            }
            .font(.subheadline)
            if let percent = meter.percent { UsageBar(percent: percent, palette: palette, height: 6) }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel([formats.label(meter), formats.value(meter), formats.reset(meter)].compactMap { $0 }.joined(separator: ", "))
    }

    @ViewBuilder private func texts(_ formats: Formats) -> some View {
        Text(formats.label(meter))
        if let reset = formats.reset(meter) { Text(reset).font(.footnote).foregroundStyle(.secondary) }
    }
}

/// A key or token, hidden unless the user asks to see it, and hidden again when the app is left.
struct SecretField: View {
    @Environment(\.scenePhase) private var phase
    @State private var isVisible = false

    var label: String
    @Binding var text: String

    var body: some View {
        HStack {
            Group {
                if isVisible { TextField(label, text: $text) } else { SecureField(label, text: $text) }
            }
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .submitLabel(.go)
            .privacySensitive()
            if !text.isEmpty {
                Button(isVisible ? "Hide" : "Show", systemImage: isVisible ? "eye.slash" : "eye") { isVisible.toggle() }
                    .labelStyle(.iconOnly)
                    .buttonStyle(.borderless)
            }
        }
        .onChange(of: phase) { if $1 != .active { isVisible = false } }
    }
}

/// A small drawing of what a kind of widget looks like.
struct KindGlyph: View {
    var kind: WidgetKind

    var body: some View {
        Group {
            switch kind {
            case .square:
                Circle().fill(.tint.opacity(0.2))
                    .overlay { Circle().inset(by: 5.5).trim(from: 0, to: 0.68).stroke(.tint, lineWidth: 11).rotationEffect(.degrees(-90)) }
                    .frame(width: 22, height: 22)
                    .padding(9)
            case .bar: bar(0.68).padding(8)
            case .list: VStack(spacing: 4.5) { bar(0.4); bar(0.85); bar(0.6) }.padding(8)
            }
        }
        .frame(width: kind == .square ? 40 : 56)
        .background(Color(.systemBackground), in: .rect(cornerRadius: 9))
        .overlay { RoundedRectangle(cornerRadius: 9).strokeBorder(.quaternary) }
        .frame(width: 56, height: 40)
        .accessibilityHidden(true)
    }

    private func bar(_ share: CGFloat) -> some View {
        Capsule().fill(.tint.opacity(0.2)).overlay(alignment: .leading) { Capsule().fill(.tint).frame(width: 40 * share) }.frame(width: 40, height: 5)
    }
}

extension Color {
    /// Readable as small text on a list, unlike the system's red.
    static let problem = Color("Problem")
}

extension WidgetKind {
    var name: String {
        switch self {
        case .square: "Square"
        case .bar: "Bar"
        case .list: "List"
        }
    }
}

extension WidgetTheme {
    var name: String { self == .glass ? "Glass" : "Material" }
}
