import Foundation
import SalkCore

/// Strictly opt-in, zero-API-key web search service invoked ONLY when the user explicitly allows
/// `web_search` (`ASK` approval or `ALWAYS_ALLOW`). Uses DuckDuckGo HTML → Instant Answer → Wikipedia.
public actor WebSearchService: WebSearchRuntimeProtocol {
    private let session: URLSession

    public init(session: URLSession? = nil) {
        if let session {
            self.session = session
        } else {
            let config = URLSessionConfiguration.ephemeral
            config.timeoutIntervalForRequest = 10
            config.timeoutIntervalForResource = 15
            config.httpCookieStorage = nil
            config.urlCache = nil
            self.session = URLSession(configuration: config)
        }
    }

    public func search(query: String, maxResults: Int = 5) async throws -> WebSearchResponse {
        let cleanQuery = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanQuery.isEmpty else {
            return WebSearchResponse(query: "", results: [])
        }
        let limit = max(1, min(8, maxResults))

        if let ddgHtml = try? await searchDuckDuckGoHTML(query: cleanQuery, limit: limit), !ddgHtml.isEmpty {
            return WebSearchResponse(query: cleanQuery, results: ddgHtml)
        }
        if let instant = try? await searchDuckDuckGoInstant(query: cleanQuery, limit: limit), !instant.isEmpty {
            return WebSearchResponse(query: cleanQuery, results: instant)
        }
        if let wiki = try? await searchWikipedia(query: cleanQuery, limit: limit), !wiki.isEmpty {
            return WebSearchResponse(query: cleanQuery, results: wiki)
        }
        return WebSearchResponse(query: cleanQuery, results: [])
    }

    private func searchDuckDuckGoHTML(query: String, limit: Int) async throws -> [WebSearchResultItem] {
        guard let encoded = query.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
              let url = URL(string: "https://html.duckduckgo.com/html/?q=\(encoded)") else {
            return []
        }
        var request = URLRequest(url: url)
        request.setValue("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)", forHTTPHeaderField: "User-Agent")
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode),
              let html = String(data: data, encoding: .utf8) else {
            return []
        }

        let titleRegex = try NSRegularExpression(
            pattern: #"<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>"#,
            options: [.caseInsensitive]
        )
        let snippetRegex = try NSRegularExpression(
            pattern: #"<(?:a|div)[^>]*class="result__snippet"[^>]*>([\s\S]*?)</(?:a|div)>"#,
            options: [.caseInsensitive]
        )

        let nsHtml = html as NSString
        let fullRange = NSRange(location: 0, length: nsHtml.length)
        let titleMatches = titleRegex.matches(in: html, range: fullRange)
        let snippetMatches = snippetRegex.matches(in: html, range: fullRange)

        var items: [WebSearchResultItem] = []
        for (idx, match) in titleMatches.enumerated() where items.count < limit {
            guard match.numberOfRanges > 2 else { continue }
            let rawHref = nsHtml.substring(with: match.range(at: 1))
            let rawTitle = nsHtml.substring(with: match.range(at: 2))
            let rawSnippet = idx < snippetMatches.count && snippetMatches[idx].numberOfRanges > 1
                ? nsHtml.substring(with: snippetMatches[idx].range(at: 1))
                : ""

            let title = stripHTML(rawTitle)
            let snippet = stripHTML(rawSnippet)
            let resolvedURL = decodeDuckDuckGoRedirect(rawHref)
            guard !title.isEmpty, !resolvedURL.isEmpty else { continue }
            items.append(WebSearchResultItem(title: title, url: resolvedURL, snippet: snippet))
        }
        return items
    }

    private func searchDuckDuckGoInstant(query: String, limit: Int) async throws -> [WebSearchResultItem] {
        guard let encoded = query.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
              let url = URL(string: "https://api.duckduckgo.com/?q=\(encoded)&format=json&no_html=1&skip_disambig=1") else {
            return []
        }
        let (data, response) = try await session.data(from: url)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return []
        }

        var items: [WebSearchResultItem] = []
        if let abstract = json["AbstractText"] as? String, !abstract.isEmpty {
            let heading = (json["Heading"] as? String)?.isEmpty == false ? (json["Heading"] as! String) : query
            let abstractURL = (json["AbstractURL"] as? String) ?? "https://duckduckgo.com"
            items.append(WebSearchResultItem(title: heading, url: abstractURL, snippet: abstract))
        }
        if let topics = json["RelatedTopics"] as? [[String: Any]] {
            for topic in topics where items.count < limit {
                if let text = topic["Text"] as? String, let firstURL = topic["FirstURL"] as? String, !text.isEmpty {
                    items.append(WebSearchResultItem(title: String(text.prefix(80)), url: firstURL, snippet: text))
                }
            }
        }
        return items
    }

    private func searchWikipedia(query: String, limit: Int) async throws -> [WebSearchResultItem] {
        guard let encoded = query.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
              let url = URL(string: "https://en.wikipedia.org/w/api.php?action=opensearch&search=\(encoded)&limit=\(limit)&format=json") else {
            return []
        }
        let (data, response) = try await session.data(from: url)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode),
              let array = try? JSONSerialization.jsonObject(with: data) as? [Any],
              array.count >= 4,
              let titles = array[1] as? [String],
              let descriptions = array[2] as? [String],
              let urls = array[3] as? [String] else {
            return []
        }

        var items: [WebSearchResultItem] = []
        for idx in 0..<min(titles.count, min(descriptions.count, urls.count)) {
            items.append(
                WebSearchResultItem(
                    title: titles[idx],
                    url: urls[idx],
                    snippet: descriptions[idx].isEmpty ? titles[idx] : descriptions[idx]
                )
            )
        }
        return items
    }

    private func decodeDuckDuckGoRedirect(_ href: String) -> String {
        if let components = URLComponents(string: href.hasPrefix("//") ? "https:\(href)" : href),
           let uddg = components.queryItems?.first(where: { $0.name == "uddg" })?.value
        {
            return uddg
        }
        return href.hasPrefix("//") ? "https:\(href)" : href
    }

    private func stripHTML(_ raw: String) -> String {
        raw
            .replacingOccurrences(of: #"<[^>]+>"#, with: " ", options: .regularExpression)
            .replacingOccurrences(of: "&amp;", with: "&")
            .replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&#x27;", with: "'")
            .replacingOccurrences(of: "&#39;", with: "'")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&nbsp;", with: " ")
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
