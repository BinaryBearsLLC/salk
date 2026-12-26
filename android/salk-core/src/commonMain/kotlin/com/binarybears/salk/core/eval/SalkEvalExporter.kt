package com.binarybears.salk.core.eval

import com.binarybears.salk.core.platform.formatFixed
import kotlinx.serialization.json.Json

/**
 * Serializes [EvalRunReport] into clean, website-ready JSON and publication-ready English Markdown.
 */
object SalkEvalExporter {
    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun toJson(report: EvalRunReport): String =
        prettyJson.encodeToString(EvalRunReport.serializer(), report)

    fun fromJson(rawJson: String): EvalRunReport =
        prettyJson.decodeFromString(EvalRunReport.serializer(), rawJson)

    fun toMarkdown(report: EvalRunReport): String = buildString {
        val env = report.environment
        appendLine("# Salk Eval Suite v${report.suiteVersion} Report")
        appendLine()
        appendLine(
            "> **Overall Salk Score**: **${fmt1(report.overallScorePercent)}%** " +
                "(${report.passedCases}/${report.totalCases} passed) · " +
                "**Model**: `${env.modelDisplayName}` (`${env.quantization}`) · " +
                "**Backend**: `${env.backendDevice}` · " +
                "**Context**: `${env.contextTokens}`",
        )
        appendLine()

        appendLine("## Environment")
        appendLine()
        appendLine("| Property | Value |")
        appendLine("| :--- | :--- |")
        appendLine("| Platform | ${env.platform} (${env.osVersionLabel}) |")
        appendLine("| App Version | ${env.appVersion} |")
        appendLine("| Suite / Schema | v${report.suiteVersion} / schema ${report.schemaVersion} |")
        appendLine("| Timestamp (UTC) | ${env.timestampUtcIso} |")
        appendLine("| Accelerator Class | ${env.acceleratorClass} |")
        appendLine("| Active Backend | ${env.backendDevice} |")
        appendLine("| Model | ${env.modelDisplayName} (`${env.modelId}`, `${env.quantization}`) |")
        appendLine("| Context Window | ${env.contextTokens} tokens |")
        appendLine("| Hardware Tier | ${env.ramTierGb} GB RAM · ${env.cpuCores} CPU cores |")
        appendLine()

        appendLine("## Category Scores")
        appendLine()
        appendLine("| Category | Passed | Score |")
        appendLine("| :--- | :---: | :---: |")
        for (cat in report.categories) {
            appendLine("| ${cat.category.displayName} | ${cat.passed} / ${cat.total} | **${fmt1(cat.scorePercent)}%** |")
        }
        appendLine("| **Overall** | **${report.passedCases} / ${report.totalCases}** | **${fmt1(report.overallScorePercent)}%** |")
        appendLine()

        appendLine("## On-Device Speed Summary")
        appendLine()
        appendLine("| Metric | Value |")
        appendLine("| :--- | ---: |")
        appendLine("| Average Decode Speed | ${fmt1(report.speed.avgDecodeTokPerSec)} tok/s |")
        appendLine("| Average Prefill Speed | ${fmt1(report.speed.avgPrefillTokPerSec)} tok/s |")
        appendLine("| Average Time to First Token (TTFT) | ${fmt1(report.speed.avgTtftMs)} ms |")
        appendLine("| Model Load Time | ${report.speed.modelLoadMs} ms |")
        appendLine("| Total Suite Duration | ${fmt1(report.speed.totalEvalDurationMs / 1000.0)} s |")
        appendLine()

        appendLine("## Per-Case Results")
        appendLine()
        appendLine("| Case ID | Category | Status | Decode | TTFT | Details |")
        appendLine("| :--- | :--- | :---: | ---: | ---: | :--- |")
        for (item in report.cases) {
            val status = if (item.passed) "PASS" else "FAIL"
            val details = if (item.passed) {
                if (item.toolCalls.isEmpty()) {
                    escapeTableCell(item.title)
                } else {
                    val tools = item.toolCalls.joinToString(", ") { "`${it.toolName}`" }
                    "${escapeTableCell(item.title)} ($tools)"
                }
            } else {
                escapeTableCell(item.failureReasons.joinToString("; "))
            }
            val decodeLabel = if (item.decodeTokPerSec > 0.0) "${fmt1(item.decodeTokPerSec)} tok/s" else "-"
            val ttftLabel = if (item.ttftMs > 0.0) "${fmt1(item.ttftMs)} ms" else "-"
            appendLine("| `${item.caseId}` | ${item.category.displayName} | **$status** | $decodeLabel | $ttftLabel | $details |")
        }
    }

    private fun fmt1(value: Double): String = formatFixed(value, 1)

    private fun escapeTableCell(raw: String): String =
        raw.replace("|", "\\|").replace("\n", " ").trim()
}
