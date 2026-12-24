import SwiftUI
import UIKit

/// Syntax-highlighted fenced code block with language badge and one-tap Copy Code button.
public struct CodeBlockView: View {
    public let code: String
    public let language: String?
    public let isStreaming: Bool

    @State private var didCopy = false
    @State private var copyResetTask: Task<Void, Never>?

    public init(code: String, language: String?, isStreaming: Bool = false) {
        self.code = code
        self.language = language
        self.isStreaming = isStreaming
    }

    private var normalizedLanguage: String {
        let trimmed = (language ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? "code" : trimmed.lowercased()
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            headerBar

            ScrollView(.horizontal, showsIndicators: true) {
                Text(SyntaxHighlighter.highlight(code: code, language: normalizedLanguage))
                    .font(SalkTheme.Typography.code)
                    .textSelection(.enabled)
                    .fixedSize(horizontal: true, vertical: false)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 12)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background(SalkTheme.Colors.codeBackground)
        .clipShape(RoundedRectangle(cornerRadius: SalkTheme.Layout.codeRadius, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: SalkTheme.Layout.codeRadius, style: .continuous)
                .strokeBorder(Color.white.opacity(0.08), lineWidth: 1)
        )
        .onDisappear {
            copyResetTask?.cancel()
        }
    }

    private var headerBar: some View {
        HStack(spacing: 8) {
            Text(normalizedLanguage)
                .font(SalkTheme.Typography.microBadge)
                .foregroundStyle(Color.white.opacity(0.72))
                .textCase(.lowercase)

            if isStreaming {
                ProgressView()
                    .controlSize(.mini)
                    .tint(SalkTheme.Colors.accent)
            }

            Spacer()

            Button {
                copyCode()
            } label: {
                HStack(spacing: 4) {
                    Image(systemName: didCopy ? "checkmark" : "doc.on.doc")
                        .font(.caption2.weight(.semibold))
                    Text(didCopy ? "Copied" : "Copy code")
                        .font(SalkTheme.Typography.microBadge)
                }
                .foregroundStyle(Color.white.opacity(didCopy ? 1 : 0.84))
                .padding(.horizontal, 12)
                .frame(minHeight: 32)
                .background(
                    Capsule()
                        .fill(Color.white.opacity(didCopy ? 0.14 : 0.08))
                )
                .padding(.vertical, 6)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(didCopy ? "Code copied" : "Copy code")
        }
        .padding(.leading, 14)
        .padding(.trailing, 6)
        .background(SalkTheme.Colors.codeHeader)
    }

    private func copyCode() {
        UIPasteboard.general.string = code
        withAnimation(.easeInOut(duration: 0.18)) {
            didCopy = true
        }
        copyResetTask?.cancel()
        copyResetTask = Task { @MainActor in
            try? await Task.sleep(for: .seconds(2))
            guard !Task.isCancelled else { return }
            withAnimation(.easeInOut(duration: 0.2)) {
                didCopy = false
            }
        }
    }
}

/// Lightweight, zero-dependency syntax highlighter tuned for Swift, Python, JS/TS, C/C++, Rust, Shell, and JSON.
private enum SyntaxHighlighter {
    private static let baseColor = Color(red: 0.91, green: 0.92, blue: 0.95)
    private static let keywordColor = Color(red: 0.96, green: 0.56, blue: 0.44)
    private static let stringColor = Color(red: 0.56, green: 0.85, blue: 0.62)
    private static let commentColor = Color(red: 0.52, green: 0.56, blue: 0.63)
    private static let numberColor = Color(red: 0.95, green: 0.78, blue: 0.45)
    private static let typeColor = Color(red: 0.51, green: 0.78, blue: 0.96)

    private static let commonKeywords: Set<String> = [
        "actor", "as", "async", "await", "break", "case", "catch", "class", "const",
        "continue", "def", "default", "defer", "do", "elif", "else", "enum", "export",
        "extension", "false", "final", "fn", "for", "from", "func", "function", "guard",
        "if", "impl", "import", "in", "init", "inout", "interface", "internal", "is",
        "lambda", "let", "match", "mut", "nil", "none", "null", "override", "private",
        "protocol", "pub", "public", "return", "self", "Self", "static", "struct",
        "super", "switch", "throw", "throws", "true", "try", "type", "typealias",
        "undefined", "use", "var", "where", "while", "yield"
    ]

    static func highlight(code: String, language: String) -> AttributedString {
        var result = AttributedString(code)
        result.foregroundColor = baseColor

        // Avoid expensive regex scanning on huge streamed blobs.
        guard code.utf8.count <= 16_000 else {
            return result
        }

        let nsText = code as NSString
        let fullRange = NSRange(location: 0, length: nsText.length)

        // Numbers
        apply(pattern: "\\b\\d+(?:\\.\\d+)?\\b", color: numberColor, in: code, nsRange: fullRange, attributed: &result)

        // Type-like PascalCase identifiers
        apply(pattern: "\\b[A-Z][A-Za-z0-9_]*\\b", color: typeColor, in: code, nsRange: fullRange, attributed: &result)

        // Keywords
        if let wordRegex = try? NSRegularExpression(pattern: "\\b[A-Za-z_][A-Za-z0-9_]*\\b") {
            let matches = wordRegex.matches(in: code, range: fullRange)
            for match in matches {
                let token = nsText.substring(with: match.range)
                if commonKeywords.contains(token),
                   let swiftRange = Range(match.range, in: code),
                   let attrRange = Range(swiftRange, in: result) {
                    result[attrRange].foregroundColor = keywordColor
                }
            }
        }

        // Strings (single & double quoted)
        apply(pattern: "\"(?:\\\\.|[^\"\\\\])*\"", color: stringColor, in: code, nsRange: fullRange, attributed: &result)
        apply(pattern: "'(?:\\\\.|[^'\\\\])*'", color: stringColor, in: code, nsRange: fullRange, attributed: &result)

        // Line comments (// and # for python/bash/yaml)
        apply(pattern: "//[^\\n]*", color: commentColor, in: code, nsRange: fullRange, attributed: &result)
        if ["python", "py", "bash", "sh", "zsh", "shell", "yaml", "yml", "ruby", "toml"].contains(language) {
            apply(pattern: "#[^\\n]*", color: commentColor, in: code, nsRange: fullRange, attributed: &result)
        }

        // Block comments /* ... */
        apply(pattern: "/\\*[\\s\\S]*?\\*/", color: commentColor, in: code, nsRange: fullRange, attributed: &result)

        return result
    }

    private static func apply(
        pattern: String,
        color: Color,
        in source: String,
        nsRange: NSRange,
        attributed: inout AttributedString
    ) {
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return }
        let matches = regex.matches(in: source, range: nsRange)
        for match in matches {
            if let swiftRange = Range(match.range, in: source),
               let attrRange = Range(swiftRange, in: attributed) {
                attributed[attrRange].foregroundColor = color
            }
        }
    }
}
