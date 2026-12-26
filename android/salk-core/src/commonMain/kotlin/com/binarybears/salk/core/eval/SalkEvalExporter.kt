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
        env.hardwareMarketingLabel?.takeIf { it.isNotBlank() }?.let {
            appendLine("| Device Class | $it |")
        }
        env.kvCacheFormat?.takeIf { it.isNotBlank() }?.let {
            appendLine("| Active KV Cache | $it |")
        }
        env.diskAssistedContextVerified?.let { verified ->
            val maxCtx = env.maxVerifiedContextTokens?.let { " (max $it tokens)" }.orEmpty()
            appendLine("| Extended SSD Context | ${if (verified) "Verified$maxCtx" else "Not enabled"} |")
        }
        if (env.calibratedReasoningBudget != null || env.calibratedMaxTokens != null) {
            val r = env.calibratedReasoningBudget?.toString() ?: "-"
            val m = env.calibratedMaxTokens?.toString() ?: "-"
            appendLine("| Calibrated Budgets | Thinking: $r · Max reply: $m tokens |")
        }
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

        report.thermalEnergy?.let { te ->
            appendLine("## Thermal, Power & Sustained Performance")
            appendLine()
            appendLine("| Metric | Value |")
            appendLine("| :--- | ---: |")
            if (te.coolDecodeTokPerSec != null && te.sustainedDecodeTokPerSec != null) {
                val retentionLabel = te.thermalRetentionPercent?.let { " (${fmt1(it)}% retention)" }.orEmpty()
                appendLine(
                    "| Cool → Sustained Decode | ${fmt1(te.coolDecodeTokPerSec)} → " +
                        "${fmt1(te.sustainedDecodeTokPerSec)} tok/s$retentionLabel |",
                )
            }
            if (te.batteryTempStartC != null || te.batteryTempPeakC != null) {
                val startC = te.batteryTempStartC?.let { "${fmt1(it)} °C" } ?: "-"
                val peakC = te.batteryTempPeakC?.let { "${fmt1(it)} °C" } ?: "-"
                val deltaC = te.batteryTempDeltaC?.let {
                    val sign = if (it >= 0.0) "+" else ""
                    " ($sign${fmt1(it)} °C)"
                }.orEmpty()
                appendLine("| Battery Temperature (Start → Peak) | $startC → $peakC$deltaC |")
            }
            if (te.thermalStateStart != null || te.thermalStatePeak != null) {
                appendLine("| OS Thermal State (Start → Peak → End) | ${te.thermalStateStart ?: "-"} → ${te.thermalStatePeak ?: "-"} → ${te.thermalStateEnd ?: "-"} |")
            }
            if (te.batteryStartPercent != null && te.batteryEndPercent != null) {
                val delta = te.batteryDeltaPercent?.let {
                    val sign = if (it > 0) "+" else ""
                    " ($sign$it%)"
                }.orEmpty()
                val powerSource = when (te.isCharging) {
                    true -> " · USB/Charging"
                    false -> " · On Battery"
                    null -> ""
                }
                appendLine("| Battery Level | ${te.batteryStartPercent}% → ${te.batteryEndPercent}%$delta$powerSource |")
            }
            if (te.avgPowerWatts != null) {
                val peakW = te.peakPowerWatts?.let { " (peak ${formatFixed(it, 2)} W)" }.orEmpty()
                appendLine("| Discharge Power | ${formatFixed(te.avgPowerWatts, 2)} W$peakW |")
            }
            if (te.estimatedEnergyMwh != null) {
                val eff = te.mwhPerThousandTokens?.let { " · ${formatFixed(it, 2)} mWh / 1K tok" }.orEmpty()
                val tpw = te.tokensPerWh?.let { " · ${fmt1(it)} tok/Wh" }.orEmpty()
                appendLine("| Estimated Energy | ${formatFixed(te.estimatedEnergyMwh, 1)} mWh$eff$tpw |")
            }
            appendLine()
        }

        report.companionBenchmarks?.let { companion ->
            if (companion.modelSpeeds.isNotEmpty()) {
                appendLine("## Companion Model Speeds")
                appendLine()
                appendLine("| Model | Backend | Decode | Prefill | TTFT | Load |")
                appendLine("| :--- | :--- | ---: | ---: | ---: | ---: |")
                for (entry in companion.modelSpeeds) {
                    appendLine(
                        "| ${escapeTableCell(entry.displayName)} | ${escapeTableCell(entry.backendDevice)} | " +
                            "${fmt1(entry.decodeTokPerSec)} tok/s | ${fmt1(entry.prefillTokPerSec)} tok/s | " +
                            "${fmt1(entry.ttftMs)} ms | ${entry.modelLoadMs} ms |",
                    )
                }
                appendLine()
            }
            if (companion.ttsSpeeds.isNotEmpty() || companion.sttSpeeds.isNotEmpty()) {
                appendLine("## On-Device Audio Speeds")
                appendLine()
                appendLine("| Pipeline | Model | Speed | Latency |")
                appendLine("| :--- | :--- | ---: | ---: |")
                for (tts in companion.ttsSpeeds) {
                    appendLine("| TTS | ${escapeTableCell(tts.displayName)} | ${fmt1(tts.realtimeFactor)}x RT | ${fmt1(tts.latencyMs)} ms |")
                }
                for (stt in companion.sttSpeeds) {
                    appendLine("| STT | ${escapeTableCell(stt.displayName)} | ${fmt1(stt.realtimeFactor)}x RT | ${fmt1(stt.latencyMs)} ms |")
                }
                appendLine()
            }
            if (companion.kvCacheChecks.isNotEmpty()) {
                appendLine("## KV Cache & Memory Checks")
                appendLine()
                for (check in companion.kvCacheChecks) {
                    appendLine("- ${escapeTableCell(check)}")
                }
                appendLine()
            }
        }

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
