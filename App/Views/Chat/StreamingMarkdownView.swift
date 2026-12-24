import SalkCore
import SwiftUI

/// Zero-dependency SwiftUI Markdown renderer backed by `SalkCore.StreamingMarkdownParser`.
/// Optimized for smooth 60 fps live token streaming including unclosed code fences,
/// headings, lists, blockquotes, horizontal rules, inline styles, and GFM tables.
public struct StreamingMarkdownView: View {
    public let markdown: String
    public let isStreaming: Bool

    public init(markdown: String, isStreaming: Bool = false) {
        self.markdown = markdown
        self.isStreaming = isStreaming
    }

    private var blocks: [MarkdownBlock] {
        StreamingMarkdownParser.parse(markdown, isStreaming: isStreaming)
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if blocks.isEmpty && isStreaming {
                StreamingPulseIndicator()
            } else {
                ForEach(blocks) { block in
                    renderBlock(block)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private func renderBlock(_ block: MarkdownBlock) -> some View {
        switch block.kind {
        case .heading(let level, let inlines, _):
            Text(InlineMarkdownRenderer.attributedString(from: inlines, baseFont: headingFont(level: level)))
                .font(headingFont(level: level))
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .textSelection(.enabled)
                .padding(.top, level <= 2 ? 6 : 3)

        case .paragraph(let inlines, _):
            Text(InlineMarkdownRenderer.attributedString(from: inlines, baseFont: SalkTheme.Typography.messageBody))
                .font(SalkTheme.Typography.messageBody)
                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                .lineSpacing(3.5)
                .textSelection(.enabled)

        case .codeBlock(let language, let code, let isClosed):
            CodeBlockView(
                code: code,
                language: language,
                isStreaming: isStreaming && !isClosed
            )

        case .bulletList(let items):
            VStack(alignment: .leading, spacing: 6) {
                ForEach(items) { item in
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(item.indentLevel > 0 ? "◦" : "•")
                            .font(SalkTheme.Typography.messageBody.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.accent)
                            .frame(width: 12, alignment: .center)

                        Text(InlineMarkdownRenderer.attributedString(from: item.inlines, baseFont: SalkTheme.Typography.messageBody))
                            .font(SalkTheme.Typography.messageBody)
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                            .lineSpacing(3)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(.leading, CGFloat(min(item.indentLevel, 4)) * 16)
                }
            }

        case .orderedList(let items):
            VStack(alignment: .leading, spacing: 6) {
                ForEach(items) { item in
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text("\(item.ordinal ?? 1).")
                            .font(SalkTheme.Typography.label.monospacedDigit().weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.accent)
                            .frame(minWidth: 22, alignment: .trailing)

                        Text(InlineMarkdownRenderer.attributedString(from: item.inlines, baseFont: SalkTheme.Typography.messageBody))
                            .font(SalkTheme.Typography.messageBody)
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                            .lineSpacing(3)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(.leading, CGFloat(min(item.indentLevel, 4)) * 16)
                }
            }

        case .blockquote(let paragraphs, _):
            HStack(alignment: .top, spacing: 10) {
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(SalkTheme.Colors.accent.opacity(0.75))
                    .frame(width: 3)

                VStack(alignment: .leading, spacing: 6) {
                    ForEach(Array(paragraphs.enumerated()), id: \.offset) { _, inlines in
                        Text(InlineMarkdownRenderer.attributedString(from: inlines, baseFont: SalkTheme.Typography.messageBody))
                            .font(SalkTheme.Typography.messageBody)
                            .foregroundStyle(SalkTheme.Colors.inkSecondary)
                            .lineSpacing(3)
                            .textSelection(.enabled)
                    }
                }
                .padding(.vertical, 2)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .background(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(SalkTheme.Colors.surfaceSecondary.opacity(0.55))
            )

        case .horizontalRule:
            Divider()
                .overlay(SalkTheme.Colors.hairline)
                .padding(.vertical, 4)

        case .table(let table):
            MarkdownTableView(table: table)
        }
    }

    private func headingFont(level: Int) -> Font {
        switch level {
        case 1: return .title2.weight(.bold)
        case 2: return .title3.weight(.semibold)
        case 3: return .headline.weight(.semibold)
        default: return .subheadline.weight(.semibold)
        }
    }
}

// MARK: - Inline AttributedString Builder

private enum InlineMarkdownRenderer {
    static func attributedString(from inlines: [MarkdownInline], baseFont: Font) -> AttributedString {
        var combined = AttributedString()
        for inline in inlines {
            combined.append(render(inline, baseFont: baseFont, isBold: false, isItalic: false))
        }
        return combined
    }

    private static func render(
        _ inline: MarkdownInline,
        baseFont: Font,
        isBold: Bool,
        isItalic: Bool
    ) -> AttributedString {
        switch inline {
        case .text(let string):
            var attr = AttributedString(string)
            attr.font = styledFont(base: baseFont, isBold: isBold, isItalic: isItalic)
            return attr

        case .bold(let children):
            var attr = AttributedString()
            for child in children {
                attr.append(render(child, baseFont: baseFont, isBold: true, isItalic: isItalic))
            }
            return attr

        case .italic(let children):
            var attr = AttributedString()
            for child in children {
                attr.append(render(child, baseFont: baseFont, isBold: isBold, isItalic: true))
            }
            return attr

        case .boldItalic(let children):
            var attr = AttributedString()
            for child in children {
                attr.append(render(child, baseFont: baseFont, isBold: true, isItalic: true))
            }
            return attr

        case .strikethrough(let children):
            var attr = AttributedString()
            for child in children {
                var part = render(child, baseFont: baseFont, isBold: isBold, isItalic: isItalic)
                part.strikethroughStyle = .single
                attr.append(part)
            }
            return attr

        case .inlineCode(let code):
            var attr = AttributedString(" \(code) ")
            attr.font = .system(.footnote, design: .monospaced)
            attr.foregroundColor = SalkTheme.Colors.accent
            attr.backgroundColor = SalkTheme.Colors.surfaceSecondary
            return attr

        case .link(let label, let urlString):
            var attr = AttributedString(label.isEmpty ? urlString : label)
            attr.foregroundColor = SalkTheme.Colors.accent
            attr.underlineStyle = .single
            if let url = URL(string: urlString),
               let scheme = url.scheme?.lowercased(),
               scheme == "https" || scheme == "http" || scheme == "mailto" {
                attr.link = url
            }
            return attr
        }
    }

    private static func styledFont(base: Font, isBold: Bool, isItalic: Bool) -> Font {
        var font = base
        if isBold { font = font.bold() }
        if isItalic { font = font.italic() }
        return font
    }
}

// MARK: - GFM Table Renderer

private struct MarkdownTableView: View {
    let table: MarkdownTable

    var body: some View {
        ScrollView(.horizontal, showsIndicators: true) {
            Grid(alignment: .leading, horizontalSpacing: 0, verticalSpacing: 0) {
                // Header row
                GridRow {
                    ForEach(Array(table.headers.enumerated()), id: \.offset) { colIndex, headerInlines in
                        Text(InlineMarkdownRenderer.attributedString(from: headerInlines, baseFont: SalkTheme.Typography.caption.weight(.semibold)))
                            .font(SalkTheme.Typography.caption.weight(.semibold))
                            .foregroundStyle(SalkTheme.Colors.inkPrimary)
                            .multilineTextAlignment(textAlignment(for: colIndex))
                            .frame(maxWidth: .infinity, alignment: frameAlignment(for: colIndex))
                            .padding(.horizontal, 12)
                            .padding(.vertical, 9)
                            .background(SalkTheme.Colors.surfaceSecondary)
                    }
                }

                Divider().overlay(SalkTheme.Colors.hairline)

                // Body rows
                ForEach(Array(table.rows.enumerated()), id: \.offset) { rowIndex, rowCells in
                    GridRow {
                        ForEach(Array(rowCells.enumerated()), id: \.offset) { colIndex, cellInlines in
                            Text(InlineMarkdownRenderer.attributedString(from: cellInlines, baseFont: SalkTheme.Typography.caption))
                                .font(SalkTheme.Typography.caption)
                                .foregroundStyle(SalkTheme.Colors.inkPrimary)
                                .multilineTextAlignment(textAlignment(for: colIndex))
                                .frame(maxWidth: .infinity, alignment: frameAlignment(for: colIndex))
                                .padding(.horizontal, 12)
                                .padding(.vertical, 8)
                                .background(
                                    rowIndex.isMultiple(of: 2)
                                        ? SalkTheme.Colors.surface
                                        : SalkTheme.Colors.surfaceSecondary.opacity(0.35)
                                )
                        }
                    }
                    if rowIndex < table.rows.count - 1 {
                        Divider().overlay(SalkTheme.Colors.hairline)
                    }
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(SalkTheme.Colors.hairline, lineWidth: 1)
            )
        }
    }

    private func alignment(for column: Int) -> MarkdownTableAlignment {
        guard column < table.alignments.count else { return .left }
        return table.alignments[column]
    }

    private func textAlignment(for column: Int) -> TextAlignment {
        switch alignment(for: column) {
        case .left: return .leading
        case .center: return .center
        case .right: return .trailing
        }
    }

    private func frameAlignment(for column: Int) -> Alignment {
        switch alignment(for: column) {
        case .left: return .leading
        case .center: return .center
        case .right: return .trailing
        }
    }
}

// MARK: - Streaming Indicator

private struct StreamingPulseIndicator: View {
    var body: some View {
        TimelineView(.animation(minimumInterval: 0.12)) { timeline in
            let tick = Int(timeline.date.timeIntervalSinceReferenceDate * 4.0) % 3
            HStack(spacing: 5) {
                ForEach(0..<3, id: \.self) { index in
                    Circle()
                        .fill(SalkTheme.Colors.accent.opacity(index == tick ? 0.95 : 0.28))
                        .frame(width: 7, height: 7)
                        .scaleEffect(index == tick ? 1.15 : 0.85)
                }
            }
            .padding(.vertical, 6)
        }
        .accessibilityLabel("Generating response")
    }
}
