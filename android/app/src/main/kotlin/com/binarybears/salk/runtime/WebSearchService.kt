package com.binarybears.salk.runtime

import android.util.Log
import com.binarybears.salk.core.protocols.WebSearchHit
import com.binarybears.salk.core.protocols.WebSearchResponse
import com.binarybears.salk.core.protocols.WebSearchRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * Privacy-first, zero-API-key, HTTPS-only web search runtime invoked strictly when the user
 * explicitly approves an on-device model's `web_search` tool call.
 *
 * Sends only the approved search query with no cookies, no user profile, and no chat history.
 * Uses DuckDuckGo HTML search as primary source with DuckDuckGo Instant Answer and Wikipedia
 * OpenSearch fallbacks.
 */
class WebSearchService(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 10_000,
) : WebSearchRuntime {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun search(query: String, maxResults: Int): WebSearchResponse = withContext(Dispatchers.IO) {
        val cleanedQuery = query.trim().take(240)
        if (cleanedQuery.isEmpty()) {
            return@withContext WebSearchResponse(query = "", results = emptyList(), source = "none")
        }
        val limit = maxResults.coerceIn(1, 8)
        val encoded = URLEncoder.encode(cleanedQuery, "UTF-8")

        // 1. Primary: DuckDuckGo HTML endpoint (live web snippets, no API key, no cookies)
        val ddgHtml = runCatching {
            val body = httpsGet("https://html.duckduckgo.com/html/?q=$encoded")
            parseDuckDuckGoHtml(body, limit)
        }.onFailure {
            Log.w(TAG, "Primary web search failed: ${it.message}")
        }.getOrDefault(emptyList())

        if (ddgHtml.isNotEmpty()) {
            Log.i(TAG, "Web search returned ${ddgHtml.size} results via ddg-html")
            return@withContext WebSearchResponse(
                query = cleanedQuery,
                results = ddgHtml,
                source = "duckduckgo",
            )
        }

        // 2. Fallback A: DuckDuckGo Instant Answer JSON API
        val ddgInstant = runCatching {
            val body = httpsGet("https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1")
            parseDuckDuckGoInstantJson(body, limit, json)
        }.onFailure {
            Log.w(TAG, "Instant Answer fallback failed: ${it.message}")
        }.getOrDefault(emptyList())

        if (ddgInstant.isNotEmpty()) {
            Log.i(TAG, "Web search returned ${ddgInstant.size} results via ddg-instant")
            return@withContext WebSearchResponse(
                query = cleanedQuery,
                results = ddgInstant,
                source = "duckduckgo-instant",
            )
        }

        // 3. Fallback B: Wikipedia search API (encyclopedic / current articles)
        val wikiResults = runCatching {
            val body = httpsGet(
                "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&format=json&utf8=1&srlimit=$limit",
            )
            parseWikipediaSearchJson(body, limit, json)
        }.onFailure {
            Log.w(TAG, "Wikipedia fallback failed: ${it.message}")
        }.getOrDefault(emptyList())

        Log.i(TAG, "Web search returned ${wikiResults.size} results via wikipedia")
        WebSearchResponse(
            query = cleanedQuery,
            results = wikiResults,
            source = if (wikiResults.isNotEmpty()) "wikipedia" else "none",
        )
    }

    private fun httpsGet(urlString: String): String {
        val conn = (URL(urlString).openConnection() as? HttpsURLConnection)
            ?: throw IOException("HTTPS required")
        return try {
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("User-Agent", "Salk/1.0 (https://github.com/BinaryBearsLLC/salk; on-device assistant)")
            conn.setRequestProperty("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
            conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")

            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(8192)
                val sb = StringBuilder()
                var total = 0
                while (total < MAX_RESPONSE_CHARS) {
                    val read = reader.read(buffer, 0, minOf(buffer.size, MAX_RESPONSE_CHARS - total))
                    if (read <= 0) break
                    sb.append(buffer, 0, read)
                    total += read
                }
                sb.toString()
            }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val TAG = "SalkWebSearch"
        private const val MAX_RESPONSE_CHARS = 262_144
        private const val MAX_SNIPPET_CHARS = 240

        private val RESULT_ANCHOR_REGEX = Regex(
            """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val RESULT_SNIPPET_REGEX = Regex(
            """<(?:a|div|span)[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div|span)>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val BLOCK_TAG_REGEX = Regex(
            "</?(?:br|p|div|li|tr|td|th|h[1-6])\\b[^>]*>",
            RegexOption.IGNORE_CASE,
        )
        private val TAG_REGEX = Regex("<[^>]+>")
        private val WHITESPACE_REGEX = Regex("\\s+")

        /** Parses titles, clean URLs, and snippets from DuckDuckGo HTML search output. */
        internal fun parseDuckDuckGoHtml(html: String, maxResults: Int): List<WebSearchHit> {
            if (html.isBlank()) return emptyList()
            val anchors = RESULT_ANCHOR_REGEX.findAll(html).toList()
            if (anchors.isEmpty()) return emptyList()

            val snippets = RESULT_SNIPPET_REGEX.findAll(html).toList()
            val hits = ArrayList<WebSearchHit>(minOf(maxResults, anchors.size))

            for ((idx, match) in anchors.withIndex()) {
                if (hits.size >= maxResults) break
                val rawHref = decodeHtmlEntities(match.groupValues[1])
                val url = extractCleanUrl(rawHref) ?: continue
                val title = stripHtml(match.groupValues[2]).take(140)
                if (title.isBlank()) continue

                // Match the closest snippet that appears after this anchor and before the next anchor.
                val nextAnchorStart = anchors.getOrNull(idx + 1)?.range?.first ?: html.length
                val matchedSnippet = snippets.firstOrNull {
                    it.range.first >= match.range.last && it.range.first < nextAnchorStart
                }?.groupValues?.get(1)?.let(::stripHtml)?.take(MAX_SNIPPET_CHARS).orEmpty()

                hits.add(WebSearchHit(title = title, snippet = matchedSnippet, url = url))
            }
            return hits
        }

        /** Unwraps DuckDuckGo redirect links (`//duckduckgo.com/l/?uddg=...`) and validates HTTPS/HTTP. */
        internal fun extractCleanUrl(rawHref: String): String? {
            val trimmed = rawHref.trim()
            if (trimmed.isEmpty()) return null
            val candidate = if (trimmed.contains("uddg=")) {
                val afterUddg = trimmed.substringAfter("uddg=").substringBefore("&")
                runCatching { URLDecoder.decode(afterUddg, "UTF-8") }.getOrNull().orEmpty()
            } else if (trimmed.startsWith("//")) {
                "https:$trimmed"
            } else {
                trimmed
            }
            return candidate.takeIf {
                it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
            }
        }

        internal fun parseDuckDuckGoInstantJson(rawJson: String, maxResults: Int, json: Json = Json { ignoreUnknownKeys = true }): List<WebSearchHit> {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
            val hits = ArrayList<WebSearchHit>(maxResults)

            val abstractText = root["AbstractText"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val abstractUrl = root["AbstractURL"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val heading = root["Heading"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (abstractText.isNotEmpty()) {
                hits.add(
                    WebSearchHit(
                        title = heading.ifEmpty { "Summary" },
                        snippet = abstractText.take(MAX_SNIPPET_CHARS),
                        url = abstractUrl.ifEmpty { "https://duckduckgo.com" },
                    ),
                )
            }

            val answer = root["Answer"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (answer.isNotEmpty() && hits.size < maxResults) {
                hits.add(
                    WebSearchHit(
                        title = "Instant Answer",
                        snippet = answer.take(MAX_SNIPPET_CHARS),
                        url = abstractUrl.ifEmpty { "https://duckduckgo.com" },
                    ),
                )
            }

            val related = root["RelatedTopics"]?.jsonArray.orEmpty()
            for (item in related) {
                if (hits.size >= maxResults) break
                val obj = item as? JsonObject ?: continue
                val text = obj["Text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val firstUrl = obj["FirstURL"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (text.isNotEmpty() && firstUrl.startsWith("http")) {
                    val title = text.substringBefore(" - ").take(100)
                    hits.add(WebSearchHit(title = title, snippet = text.take(MAX_SNIPPET_CHARS), url = firstUrl))
                }
            }
            return hits
        }

        internal fun parseWikipediaSearchJson(rawJson: String, maxResults: Int, json: Json = Json { ignoreUnknownKeys = true }): List<WebSearchHit> {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
            val items = root["query"]?.jsonObject?.get("search")?.jsonArray.orEmpty()
            val hits = ArrayList<WebSearchHit>(minOf(maxResults, items.size))
            for (el in items) {
                if (hits.size >= maxResults) break
                val obj = el as? JsonObject ?: continue
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val snippet = obj["snippet"]?.jsonPrimitive?.contentOrNull?.let(::stripHtml)?.take(MAX_SNIPPET_CHARS).orEmpty()
                if (title.isNotEmpty()) {
                    val slug = URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
                    hits.add(
                        WebSearchHit(
                            title = title,
                            snippet = snippet,
                            url = "https://en.wikipedia.org/wiki/$slug",
                        ),
                    )
                }
            }
            return hits
        }

        internal fun stripHtml(raw: String): String =
            decodeHtmlEntities(
                TAG_REGEX.replace(BLOCK_TAG_REGEX.replace(raw, " "), ""),
            )
                .replace(WHITESPACE_REGEX, " ")
                .trim()

        internal fun decodeHtmlEntities(text: String): String = text
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
    }
}
