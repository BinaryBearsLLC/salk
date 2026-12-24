import Foundation
import XCTest
@testable import SalkCore

final class StreamingMarkdownParserTests: XCTestCase {
    func testHeadingsParagraphsRulesAndBlockquotes() {
        let md = """
        # Jonas Salk
        ## Free, Private, Offline AI ##

        > Could you patent the sun?
        >
        > Second quote paragraph.

        ---

        A normal paragraph with **bold**, *italic*, _also italic_, ***both***, ~~old~~, `code_var`, and [Salk](https://example.com).
        """

        let blocks = StreamingMarkdownParser.parse(md)
        XCTAssertEqual(blocks.count, 5)

        if case .heading(let level, _, let text) = blocks[0].kind {
            XCTAssertEqual(level, 1)
            XCTAssertEqual(text, "Jonas Salk")
        } else {
            XCTFail("Expected h1")
        }

        if case .heading(let level, _, let text) = blocks[1].kind {
            XCTAssertEqual(level, 2)
            XCTAssertEqual(text, "Free, Private, Offline AI")
        } else {
            XCTFail("Expected h2")
        }

        if case .blockquote(let paragraphs, _) = blocks[2].kind {
            XCTAssertEqual(paragraphs.count, 2)
            XCTAssertEqual(paragraphs[0].map(\.plainText).joined(), "Could you patent the sun?")
        } else {
            XCTFail("Expected blockquote")
        }

        XCTAssertEqual(blocks[3].kind, .horizontalRule)

        if case .paragraph(let inlines, _) = blocks[4].kind {
            XCTAssertTrue(inlines.contains(.bold([.text("bold")])))
            XCTAssertTrue(inlines.contains(.italic([.text("italic")])))
            XCTAssertTrue(inlines.contains(.italic([.text("also italic")])))
            XCTAssertTrue(inlines.contains(.boldItalic([.text("both")])))
            XCTAssertTrue(inlines.contains(.strikethrough([.text("old")])))
            XCTAssertTrue(inlines.contains(.inlineCode("code_var")))
            XCTAssertTrue(inlines.contains(.link(text: "Salk", url: "https://example.com")))
        } else {
            XCTFail("Expected paragraph")
        }
    }

    func testListsAndGFMTable() {
        let md = """
        - First bullet
        - Second bullet with `inline`
          - Nested bullet

        1. Step one
        2. Step two

        | Model | Size | RAM |
        | :--- | :---: | ---: |
        | Qwen3.5-4B | 2.74 GB | 3.5 GB |
        | Supertonic 3 | 127 MB | 0.3 GB |
        """

        let blocks = StreamingMarkdownParser.parse(md)
        XCTAssertEqual(blocks.count, 3)

        if case .bulletList(let items) = blocks[0].kind {
            XCTAssertEqual(items.count, 3)
            XCTAssertEqual(items[0].indentLevel, 0)
            XCTAssertEqual(items[2].indentLevel, 1)
        } else {
            XCTFail("Expected bullet list")
        }

        if case .orderedList(let items) = blocks[1].kind {
            XCTAssertEqual(items.count, 2)
            XCTAssertEqual(items[0].ordinal, 1)
            XCTAssertEqual(items[1].ordinal, 2)
        } else {
            XCTFail("Expected ordered list")
        }

        if case .table(let table) = blocks[2].kind {
            XCTAssertEqual(table.headers.count, 3)
            XCTAssertEqual(table.alignments, [.left, .center, .right])
            XCTAssertEqual(table.rows.count, 2)
            XCTAssertEqual(table.rows[0][0].map(\.plainText).joined(), "Qwen3.5-4B")
        } else {
            XCTFail("Expected GFM table")
        }
    }

    func testStreamingUnclosedCodeFenceTransitionsCleanlyToClosed() {
        var parser = StreamingMarkdownParser()

        parser.append("Here is Swift:\n\n```swift\nlet x = ")
        XCTAssertEqual(parser.blocks.count, 2)
        if case .codeBlock(let lang, let code, let isClosed) = parser.blocks[1].kind {
            XCTAssertEqual(lang, "swift")
            XCTAssertEqual(code, "let x = ")
            XCTAssertFalse(isClosed)
        } else {
            XCTFail("Expected unclosed streaming code block")
        }

        let stableID = parser.blocks[1].id
        parser.append("42\nprint(x)\n```")
        parser.finish()

        XCTAssertEqual(parser.blocks.count, 2)
        XCTAssertEqual(parser.blocks[1].id, stableID)
        if case .codeBlock(let lang, let code, let isClosed) = parser.blocks[1].kind {
            XCTAssertEqual(lang, "swift")
            XCTAssertEqual(code, "let x = 42\nprint(x)")
            XCTAssertTrue(isClosed)
        } else {
            XCTFail("Expected closed code block")
        }
    }

    func testSnakeCaseAndUnclosedStreamingInlineMarkersRemainIntact() {
        let snakeInlines = StreamingMarkdownParser.parseInlines("Use cache_type_k and flash_attention")
        XCTAssertEqual(snakeInlines, [.text("Use cache_type_k and flash_attention")])

        let partial = StreamingMarkdownParser.parseInlines("Streaming **unclosed bold and `unclosed code")
        XCTAssertEqual(partial.map(\.plainText).joined(), "Streaming **unclosed bold and `unclosed code")
    }
}
