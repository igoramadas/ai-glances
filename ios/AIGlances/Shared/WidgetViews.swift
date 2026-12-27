import AppIntents
import SwiftUI
import WidgetKit

extension RGB {
    var color: Color { Color(.sRGB, red: red, green: green, blue: blue, opacity: alpha) }
}

/// One widget without its background. The app's previews draw the same views as the Home Screen.
struct WidgetContentView: View {
    var config: WidgetConfig
    var content: [ProviderContent]
    var palette: WidgetPalette
    var formats: Formats

    var body: some View {
        if let first = content.first {
            switch config.kind {
            case .square: SquareView(config: config, item: first, palette: palette, formats: formats)
            case .bar: BarView(config: config, item: first, palette: palette, formats: formats)
            case .list: ListView(config: config, content: content, palette: palette, formats: formats)
            }
        } else {
            VStack(spacing: 6) {
                Image(systemName: "plus.circle").font(.title2).foregroundStyle(palette.accent.color)
                Text("Open AI Glances to connect a provider").font(.footnote).multilineTextAlignment(.center)
                    .foregroundStyle(palette.text.color).minimumScaleFactor(0.7)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .accessibilityElement(children: .combine)
        }
    }
}

/// Material is a flat color. Glass adds soft light from above and a bright rim. In the Clear and Tinted looks iOS replaces
/// this with real Liquid Glass.
struct WidgetBackgroundView: View {
    var config: WidgetConfig
    var palette: WidgetPalette

    var body: some View {
        ZStack {
            palette.fill.color
            if config.theme == .glass {
                LinearGradient(
                    stops: [
                        .init(color: .white.opacity(palette.sheen), location: 0),
                        .init(color: .white.opacity(palette.sheen / 5), location: 0.35), .init(color: .clear, location: 0.7),
                        .init(color: .white.opacity(palette.sheen / 3), location: 1),
                    ],
                    startPoint: .top, endPoint: .bottom
                )
            }
            if config.borderStyle == .black {
                ContainerRelativeShape().strokeBorder(.black, lineWidth: 1.25)
            } else if config.showsGlassRim {
                ContainerRelativeShape().strokeBorder(
                    LinearGradient(
                        stops: [
                            .init(color: .white.opacity(0.8), location: 0), .init(color: .white.opacity(0.2), location: 0.4),
                            .init(color: .white.opacity(0.1), location: 0.65), .init(color: .white.opacity(0.5), location: 1),
                        ],
                        startPoint: .topLeading, endPoint: .bottomTrailing
                    ),
                    lineWidth: 1.25
                )
            }
        }
    }
}

private struct SquareView: View {
    var config: WidgetConfig
    var item: ProviderContent
    var palette: WidgetPalette
    var formats: Formats

    var body: some View {
        // The first one that fits: large text sizes leave out the reset time, then the header.
        ViewThatFits(in: .vertical) {
            layout(header: true, reset: config.showReset)
            layout(header: true, reset: false)
            layout(header: false, reset: false)
        }
    }

    private func layout(header: Bool, reset: Bool) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if header {
                HStack(spacing: 6) {
                    ProviderName(item: item, palette: palette, avatarStyle: config.avatarStyle)
                    Spacer(minLength: 0)
                    RefreshButton(content: [item], palette: palette)
                }
            }
            figure(reset: reset)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(formats.spoken(item, item.main))
        }
    }

    // Only a percentage can be drawn as a pie; a balance is always a number.
    @ViewBuilder private func figure(reset: Bool) -> some View {
        if let meter = item.main, let percent = meter.percent, config.style == .pie {
            VStack(spacing: 4) {
                Pie(percent: percent, palette: palette, color: palette.barColor(percent, provider: item.provider))
                    .frame(minHeight: 40, idealHeight: 52, maxHeight: .infinity)
                    .frame(maxWidth: .infinity)
                HStack(spacing: 6) {
                    Text(formats.value(meter)).font(.title3.bold()).foregroundStyle(palette.text.color).invalidatableContent().layoutPriority(1)
                    details(meter, reset: reset)
                    Spacer(minLength: 0)
                }
                .lineLimit(1)
            }
        } else {
            VStack(alignment: .leading, spacing: 0) {
                Spacer(minLength: 0)
                Text(item.main.map(formats.value) ?? "–")
                    .font(.system(.largeTitle, design: .rounded, weight: .semibold))
                    .foregroundStyle((item.main?.percent.map { palette.barColor($0, provider: item.provider) } ?? palette.text).color)
                    .minimumScaleFactor(0.5)
                    .invalidatableContent()
                details(item.main, reset: reset)
            }
            .lineLimit(1)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func details(_ meter: Meter?, reset: Bool) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if let status = formats.status(item) {
                Text(item.isDemo ? "\(Formats.demo) · \(status)" : status)
                    .foregroundStyle((item.needsAttention ? palette.high : palette.textSecondary).color)
                    .lineLimit(2).minimumScaleFactor(0.8)
            } else if let meter {
                label(meter).foregroundStyle(palette.textSecondary.color)
                if reset, let long = formats.reset(meter) {
                    ViewThatFits(in: .horizontal) {
                        Text(long)
                        Text(formats.resetDay(meter) ?? long)
                        // No reset time at all says more than half of one.
                        Color.clear.frame(width: 0, height: 0)
                    }
                    .foregroundStyle(palette.textSecondary.color)
                }
            }
        }
        .font(.caption2)
    }

    @ViewBuilder private func label(_ meter: Meter) -> some View {
        if item.isDemo {
            ViewThatFits(in: .horizontal) { ForEach(formats.labels(item, meter), id: \.self) { Text($0) } }
        } else {
            Text(formats.label(meter)).minimumScaleFactor(0.7)
        }
    }
}

private struct BarView: View {
    var config: WidgetConfig
    var item: ProviderContent
    var palette: WidgetPalette
    var formats: Formats

    var body: some View {
        if config.allLimits && item.meters.count > 1 {
            ViewThatFits(in: .vertical) {
                ForEach(Array((2...min(item.meters.count, 6)).reversed()), id: \.self) { limits($0) }
                single
            }
        } else {
            single
        }
    }

    private func limits(_ count: Int) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                ProviderName(item: item, palette: palette, avatarStyle: config.avatarStyle)
                Spacer(minLength: 0)
                StatusLine(item: item, palette: palette, formats: formats)
                RefreshButton(content: [item], palette: palette)
            }
            ForEach(Array(item.meters.prefix(count).sorted { $0.window < $1.window }.enumerated()), id: \.offset) { _, meter in
                // Spreads the limits over the height that is left.
                Spacer(minLength: 8)
                MeterLine(config: config, item: item, meter: meter, barHeight: count == 2 ? 10 : 6, palette: palette, formats: formats)
            }
        }
    }

    private var single: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                ProviderName(item: item, palette: palette, avatarStyle: config.avatarStyle)
                Spacer(minLength: 0)
                RefreshButton(content: [item], palette: palette)
            }
            Spacer(minLength: 0)
            Group {
                HStack(alignment: .firstTextBaseline) {
                    Text(item.main.map(formats.value) ?? "–").font(.title.bold()).foregroundStyle(palette.text.color)
                        .minimumScaleFactor(0.6).invalidatableContent()
                    Spacer(minLength: 8)
                    if let status = formats.status(item) {
                        Text(item.isDemo ? "\(Formats.demo) · \(status)" : status)
                            .foregroundStyle((item.needsAttention ? palette.high : palette.textSecondary).color)
                    } else if let main = item.main {
                        let labels = formats.labels(item, main)
                        let reset = config.showReset ? formats.reset(main) : nil
                        // Only the demo has more than one: its mark stays when there is little room.
                        ViewThatFits(in: .horizontal) {
                            ForEach([[labels[0], reset].compactMap { $0 }.joined(separator: " · ")] + labels.dropFirst(), id: \.self) { Text($0) }
                        }
                        .foregroundStyle(palette.textSecondary.color)
                    }
                }
                .font(.footnote)
                .lineLimit(1)
                if let percent = item.main?.percent {
                    UsageBar(percent: percent, palette: palette, height: 12, color: palette.barColor(percent, provider: item.provider))
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(formats.spoken(item, item.main))
        }
    }
}

private struct ListView: View {
    var config: WidgetConfig
    var content: [ProviderContent]
    var palette: WidgetPalette
    var formats: Formats

    var body: some View {
        ViewThatFits(in: .vertical) {
            ForEach(Array((1...content.count).reversed()), id: \.self) { rows($0) }
        }
    }

    private func rows(_ count: Int) -> some View {
        let compact = config.listStyle == .compact
        return VStack(alignment: .leading, spacing: compact ? 0 : 8) {
            VStack(alignment: .leading, spacing: compact ? 4 : 8) {
                ForEach(content.prefix(count), id: \.provider) { item in
                    if compact {
                        CompactMeterLine(config: config, item: item, palette: palette, formats: formats)
                    } else {
                        MeterLine(config: config, item: item, meter: item.main, named: true, palette: palette, formats: formats)
                    }
                }
            }
            Spacer(minLength: 0)
            HStack {
                Text(footer(hidden: content.count - count))
                    .font(compact ? .system(size: 10) : .caption2)
                    .lineLimit(1)
                    .foregroundStyle(palette.textSecondary.color)
                Spacer(minLength: 0)
                RefreshButton(content: content, palette: palette)
            }
            .padding(.top, compact ? 4 : 0)
        }
    }

    private func footer(hidden: Int) -> String {
        // The oldest reading, so that the time holds for every row.
        let updated = content.filter { $0.status == .ok }.compactMap(\.fetchedAt).min().map(formats.updated)
        let demo = !content.contains(where: \.isDemo) ? nil : content.allSatisfy(\.isDemo) ? Formats.demo : "Partly demo"
        return [demo, updated, hidden > 0 ? "\(hidden) more" : nil].compactMap { $0 }.joined(separator: " · ")
    }
}

private struct CompactMeterLine: View {
    var config: WidgetConfig
    var item: ProviderContent
    var palette: WidgetPalette
    var formats: Formats

    var body: some View {
        HStack(spacing: 8) {
            ProviderAvatar(info: ProviderInfo[item.provider], palette: palette, style: config.avatarStyle)
            if let meter = item.main, let percent = meter.percent {
                UsageBar(percent: percent, palette: palette, height: 6, color: palette.barColor(percent, provider: item.provider))
                    .frame(minWidth: 44)
                Text(formats.windowShort(meter.window))
                    .font(.system(size: 11, weight: .medium))
                    .lineLimit(1)
                    .foregroundStyle(palette.textSecondary.color)
                    .frame(width: 26, alignment: .trailing)
            } else {
                Spacer(minLength: 0)
            }
            detail
                .font(.caption2)
                .foregroundStyle((item.needsAttention ? palette.high : palette.textSecondary).color)
                .lineLimit(1)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(formats.spoken(item, item.main))
    }

    @ViewBuilder private var detail: some View {
        if let detail = formats.compactValueOrStatus(item) {
            Text(detail).invalidatableContent()
        } else if let meter = item.main, config.showReset {
            Text(formats.resetDuration(meter) ?? "")
                .minimumScaleFactor(0.8)
                .frame(width: 38, alignment: .trailing)
        }
    }
}

/// One limit: its name (or the provider's), when it resets, how much is used, and a bar.
private struct MeterLine: View {
    var config: WidgetConfig
    var item: ProviderContent
    var meter: Meter?
    var named = false
    var barHeight: CGFloat = 6
    var palette: WidgetPalette
    var formats: Formats

    var body: some View {
        VStack(spacing: 4) {
            HStack(spacing: 6) {
                if named {
                    ProviderName(item: item, palette: palette, avatarStyle: config.avatarStyle).layoutPriority(1)
                } else {
                    Text(meter.map(formats.label) ?? "").fontWeight(.medium).foregroundStyle(palette.text.color).layoutPriority(1)
                }
                // The longest text that fits, so that nothing ends in dots halfway through a time.
                ViewThatFits(in: .horizontal) {
                    ForEach(details, id: \.self) { Text($0) }
                    Text(verbatim: "")
                }
                .font(.caption2)
                .foregroundStyle((named && item.needsAttention ? palette.high : palette.textSecondary).color)
                Spacer(minLength: 0)
                Text(meter.map(formats.value) ?? "").fontWeight(.semibold).foregroundStyle(palette.text.color).layoutPriority(2)
                    .invalidatableContent()
            }
            .font(.footnote)
            .lineLimit(1)
            if let percent = meter?.percent {
                UsageBar(percent: percent, palette: palette, height: barHeight, color: palette.barColor(percent, provider: item.provider))
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(formats.spoken(item, meter))
    }

    private var details: [String] {
        if named, let status = formats.status(item) { return [status] }
        guard let meter else { return [] }
        let label = named ? formats.label(meter) : nil
        let resets = config.showReset ? [formats.reset(meter), formats.resetDay(meter)] : []
        let texts = (resets + [nil]).map { [label, $0].compactMap { $0 }.joined(separator: " · ") }
        return texts.reduce(into: []) { if !$1.isEmpty && !$0.contains($1) { $0.append($1) } }
    }
}

private struct StatusLine: View {
    var item: ProviderContent
    var palette: WidgetPalette
    var formats: Formats

    var body: some View {
        Text([item.isDemo ? Formats.demo : nil, formats.status(item) ?? item.fetchedAt.map(formats.updated)].compactMap { $0 }.joined(separator: " · "))
            .font(.caption2)
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            .foregroundStyle((item.needsAttention ? palette.high : palette.textSecondary).color)
    }
}

private struct ProviderAvatar: View {
    var info: ProviderInfo
    var palette: WidgetPalette
    var style: AvatarStyle

    var body: some View {
        let logo = info.avatarLogo(style)
        let colors = logo == nil ? (tint: palette.onTrack, background: palette.track) : palette.logoColors(info)
        Group {
            if let logo {
                Image(logo).renderingMode(.template).resizable().scaledToFit().frame(width: 15, height: 15)
            } else {
                Text(info.monogram).font(.system(size: 10, weight: .bold))
            }
        }
        .foregroundStyle(colors.tint.color)
        .frame(width: 22, height: 22)
        .background(colors.background.color, in: .circle)
        .accessibilityHidden(true)
    }
}

private struct ProviderName: View {
    var item: ProviderContent
    var palette: WidgetPalette
    var avatarStyle: AvatarStyle

    var body: some View {
        let info = ProviderInfo[item.provider]
        // Give the full name priority on narrow widgets.
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 6) {
                ProviderAvatar(info: info, palette: palette, style: avatarStyle)
                name(info)
            }
            name(info)
            name(info).minimumScaleFactor(0.7)
        }
    }

    private func name(_ info: ProviderInfo) -> some View {
        Text(info.name).font(.footnote.weight(.semibold)).lineLimit(1).foregroundStyle(palette.text.color)
    }
}

private struct RefreshButton: View {
    var content: [ProviderContent]
    var palette: WidgetPalette

    var body: some View {
        Button(intent: RefreshIntent(content.map(\.provider))) {
            Image(systemName: "arrow.clockwise")
                .font(.caption.weight(.semibold))
                .foregroundStyle(palette.textSecondary.color)
                .frame(width: 44, height: 44)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        // Large enough to hit, without taking that room from the figures.
        .padding(.vertical, -13)
        .padding(.leading, -13)
        .padding(.trailing, -14)
        .accessibilityLabel("Refresh")
    }
}

struct UsageBar: View {
    var percent: Double
    var palette: WidgetPalette
    var height: CGFloat
    var color: RGB?

    var body: some View {
        Capsule()
            .fill(palette.track.color)
            .overlay(alignment: .leading) {
                GeometryReader { space in
                    Capsule()
                        .fill((color ?? palette.level(percent)).color)
                        // Never narrower than its round ends, unless nothing was used.
                        .frame(width: percent <= 0 ? 0 : max(height, space.size.width * min(percent / 100, 1)))
                }
                .widgetAccentable()
            }
            .frame(height: height)
    }
}

private struct Pie: View {
    var percent: Double
    var palette: WidgetPalette
    var color: RGB

    var body: some View {
        ZStack {
            Circle().fill(palette.track.color)
            Slice(share: min(max(percent / 100, 0), 1)).fill(color.color).widgetAccentable()
        }
        .aspectRatio(1, contentMode: .fit)
    }

    /// A part of a circle, from 12 o'clock.
    private struct Slice: Shape {
        var share: Double

        func path(in rect: CGRect) -> Path {
            if share >= 1 { return Path(ellipseIn: rect) }
            let center = CGPoint(x: rect.midX, y: rect.midY)
            var path = Path()
            path.move(to: center)
            path.addArc(
                center: center, radius: min(rect.width, rect.height) / 2, startAngle: .degrees(-90),
                endAngle: .degrees(-90 + share * 360), clockwise: false
            )
            path.closeSubpath()
            return path
        }
    }
}
