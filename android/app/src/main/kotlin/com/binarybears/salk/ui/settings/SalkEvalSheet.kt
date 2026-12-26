package com.binarybears.salk.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.domain.HardwareBackendMode
import com.binarybears.salk.core.eval.EvalCaseResult
import com.binarybears.salk.core.eval.EvalCategorySummary
import com.binarybears.salk.core.eval.EvalRunReport
import com.binarybears.salk.core.eval.SALK_EVAL_SUITE_VERSION
import com.binarybears.salk.core.eval.SalkEvalExporter
import com.binarybears.salk.core.eval.SalkEvalSuite
import com.binarybears.salk.runtime.EvalRunUiState
import com.binarybears.salk.ui.theme.SalkButtonStyle
import com.binarybears.salk.ui.theme.SalkCardContainer
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkNoticeCard
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkSectionHeader
import com.binarybears.salk.ui.theme.SalkSheet
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.rememberSalkHaptics
import kotlinx.coroutines.delay
import java.util.Locale

private val PASS_GREEN_DARK = Color(0xFF38C6B0)
private val PASS_GREEN_LIGHT = Color(0xFF108472)

/**
 * Advanced Solar sheet running and inspecting the deterministic [SalkEvalSuite] benchmark
 * (`v1.0.0`, 28 cases across 5 categories) with live progress, category bars, speed telemetry,
 * per-case pass/fail breakdown, and website-ready JSON / Markdown export.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SalkEvalSheet(
    evalState: EvalRunUiState,
    activeEngineLabel: String,
    isNpuHardwareAvailable: Boolean,
    onStartEval: (engineOverride: HardwareBackendMode?) -> Unit,
    onCancelEval: () -> Unit,
    onShareJson: (String) -> Unit,
    onCopyMarkdown: (String) -> Unit,
    onDismiss: () -> Unit,
    latestJsonProvider: () -> String? = { null },
    latestMarkdownProvider: () -> String? = { null },
    isControllerAvailable: Boolean = true,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    var selectedOverride by remember { mutableStateOf<HardwareBackendMode?>(null) }
    var showCaseDetails by remember { mutableStateOf(false) }
    var copiedMarkdown by remember { mutableStateOf(false) }

    LaunchedEffect(copiedMarkdown) {
        if (copiedMarkdown) {
            delay(2_000L)
            copiedMarkdown = false
        }
    }

    val isRunning = evalState is EvalRunUiState.Running
    val engineChoices = remember(isNpuHardwareAvailable) {
        buildList<Pair<String, HardwareBackendMode?>> {
            add("Current" to null)
            add("Auto" to HardwareBackendMode.AUTO)
            if (isNpuHardwareAvailable) add("NPU" to HardwareBackendMode.NPU)
            add("GPU" to HardwareBackendMode.GPU)
            add("CPU" to HardwareBackendMode.CPU)
        }
    }

    SalkSheet(
        onDismissRequest = onDismiss,
        title = "Quality benchmark",
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header metadata + active engine chip
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Salk Eval Suite v$SALK_EVAL_SUITE_VERSION · ${SalkEvalSuite.defaultCases.size} tests",
                    style = SalkType.captionMedium,
                    color = c.inkSecondary,
                )
                EvalChipBadge(
                    text = activeEngineLabel,
                    emphasized = true,
                )
            }

            // Quick engine override selector
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "TARGET ENGINE",
                    style = SalkType.overline,
                    color = c.inkTertiary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    engineChoices.forEach { (label, mode) ->
                        val selected = selectedOverride == mode
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(SalkRadius.pill))
                                .background(if (selected) c.accent.copy(alpha = 0.16f) else c.surfaceSecondary)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) c.accent else c.hairline,
                                    shape = RoundedCornerShape(SalkRadius.pill),
                                )
                                .clickable(enabled = !isRunning) {
                                    haptics.tick()
                                    selectedOverride = mode
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = label,
                                style = SalkType.captionMedium,
                                color = if (selected) c.accent else c.inkPrimary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }

            // Primary action CTA
            when (evalState) {
                is EvalRunUiState.Running -> {
                    SalkFilledButton(
                        text = "Stop",
                        style = SalkButtonStyle.DANGER,
                        icon = Icons.Rounded.Stop,
                        onClick = {
                            haptics.warning()
                            onCancelEval()
                        },
                    )
                }
                is EvalRunUiState.Completed -> {
                    SalkFilledButton(
                        text = "Run Eval Suite",
                        style = SalkButtonStyle.NEUTRAL,
                        icon = Icons.Rounded.Refresh,
                        enabled = isControllerAvailable,
                        onClick = {
                            haptics.tap()
                            onStartEval(selectedOverride)
                        },
                    )
                }
                else -> {
                    SalkFilledButton(
                        text = "Run Eval Suite",
                        style = SalkButtonStyle.PRIMARY,
                        icon = Icons.Rounded.PlayArrow,
                        enabled = isControllerAvailable,
                        onClick = {
                            haptics.tap()
                            onStartEval(selectedOverride)
                        },
                    )
                }
            }

            // State body
            when (evalState) {
                is EvalRunUiState.Idle -> {
                    SalkCardContainer {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Deterministic on-device quality check",
                                style = SalkType.bodyMedium,
                                color = c.inkPrimary,
                            )
                            Text(
                                text = "Runs 28 isolated offline tests across Tool Precision, RAG Grounding, Personal Memory, Reasoning & Honesty, and Voice Readiness. Never reads or modifies your personal chats, memory, or manuals.",
                                style = SalkType.caption,
                                color = c.inkSecondary,
                            )
                        }
                    }
                }

                is EvalRunUiState.Running -> {
                    val progressFraction = if (evalState.totalCases > 0) {
                        (evalState.completedCases.toFloat() / evalState.totalCases.toFloat()).coerceIn(0.03f, 1f)
                    } else {
                        0f
                    }
                    SalkCardContainer {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${evalState.currentIndex} / ${evalState.totalCases} · ${evalState.currentCategory.displayName}",
                                    style = SalkType.captionMedium,
                                    color = c.accent,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${evalState.partialPassed} passed",
                                    style = SalkType.captionMedium,
                                    color = c.inkSecondary,
                                )
                            }
                            LinearProgressIndicator(
                                progress = { progressFraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(SalkRadius.pill)),
                                color = c.accent,
                                trackColor = c.surfaceSecondary,
                            )
                            Text(
                                text = evalState.currentTitle,
                                style = SalkType.subbody,
                                color = c.inkPrimary,
                            )
                            Text(
                                text = "${evalState.completedCases} of ${evalState.totalCases} completed · Keeping screen awake",
                                style = SalkType.caption,
                                color = c.inkTertiary,
                            )
                        }
                    }
                }

                is EvalRunUiState.Failed -> {
                    SalkNoticeCard(
                        title = "Eval Suite stopped",
                        body = evalState.message,
                        isDanger = true,
                    )
                }

                is EvalRunUiState.Completed -> {
                    EvalCompletedContent(
                        report = evalState.report,
                        showCaseDetails = showCaseDetails,
                        copiedMarkdown = copiedMarkdown,
                        onToggleCaseDetails = {
                            haptics.tick()
                            showCaseDetails = !showCaseDetails
                        },
                        onShareJson = {
                            haptics.tap()
                            val json = latestJsonProvider() ?: SalkEvalExporter.toJson(evalState.report)
                            onShareJson(json)
                        },
                        onCopyMarkdown = {
                            haptics.confirm()
                            val md = latestMarkdownProvider() ?: SalkEvalExporter.toMarkdown(evalState.report)
                            onCopyMarkdown(md)
                            copiedMarkdown = true
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun EvalCompletedContent(
    report: EvalRunReport,
    showCaseDetails: Boolean,
    copiedMarkdown: Boolean,
    onToggleCaseDetails: () -> Unit,
    onShareJson: () -> Unit,
    onCopyMarkdown: () -> Unit,
) {
    val c = SalkTheme.colors
    val passGreen = if (c.isDark) PASS_GREEN_DARK else PASS_GREEN_LIGHT

    // 1. Overall Score Card
    SalkCardContainer {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "OVERALL SALK SCORE",
                style = SalkType.overline,
                color = c.inkTertiary,
            )
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = String.format(Locale.US, "%.1f%%", report.overallScorePercent),
                    style = SalkType.hero,
                    color = c.accent,
                )
                Text(
                    text = "${report.passedCases} / ${report.totalCases} passed",
                    style = SalkType.bodyMedium,
                    color = c.inkPrimary,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            val ctxLabel = if (report.environment.contextTokens >= 1024) {
                "${report.environment.contextTokens / 1024}K ctx"
            } else {
                "${report.environment.contextTokens} ctx"
            }
            Text(
                text = "${report.environment.modelDisplayName} · ${report.environment.backendDevice} · $ctxLabel · ${report.environment.ramTierGb} GB tier",
                style = SalkType.caption,
                color = c.inkSecondary,
            )
        }
    }

    // 2. Category Breakdown Bars
    Column {
        SalkSectionHeader(title = "Categories")
        SalkCardContainer {
            report.categories.forEachIndexed { idx, summary ->
                if (idx > 0) SalkHairline()
                EvalCategoryRow(summary = summary, passGreen = passGreen)
            }
        }
    }

    // 3. Speed Summary Strip
    Column {
        SalkSectionHeader(title = "Speed summary")
        SalkCardContainer {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SpeedMetricCell(
                    label = "Decode",
                    value = String.format(Locale.US, "%.1f tok/s", report.speed.avgDecodeTokPerSec),
                    modifier = Modifier.weight(1f),
                )
                SpeedMetricCell(
                    label = "Prefill",
                    value = String.format(Locale.US, "%.0f tok/s", report.speed.avgPrefillTokPerSec),
                    modifier = Modifier.weight(1f),
                )
                SpeedMetricCell(
                    label = "Avg TTFT",
                    value = "${report.speed.avgTtftMs.toLong()} ms",
                    modifier = Modifier.weight(1f),
                )
                SpeedMetricCell(
                    label = "Model load",
                    value = String.format(Locale.US, "%.2fs", report.speed.modelLoadMs / 1000.0),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    // 4. Export Actions (Share JSON & Copy Markdown)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SalkFilledButton(
            text = "Share JSON",
            style = SalkButtonStyle.PRIMARY,
            icon = Icons.Rounded.Share,
            onClick = onShareJson,
            modifier = Modifier.weight(1f),
        )
        SalkFilledButton(
            text = if (copiedMarkdown) "Copied!" else "Copy Markdown",
            style = SalkButtonStyle.OUTLINE,
            icon = Icons.Rounded.ContentCopy,
            onClick = onCopyMarkdown,
            modifier = Modifier.weight(1f),
        )
    }

    // 5. Expandable Per-Case Pass/Fail List
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onToggleCaseDetails)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "PER-CASE DETAILS (${report.passedCases}/${report.totalCases})",
                style = SalkType.overline,
                color = c.inkTertiary,
            )
            Icon(
                imageVector = if (showCaseDetails) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (showCaseDetails) "Hide case details" else "Show case details",
                tint = c.inkTertiary,
                modifier = Modifier.size(18.dp),
            )
        }

        AnimatedVisibility(visible = showCaseDetails) {
            SalkCardContainer {
                report.cases.forEachIndexed { idx, caseResult ->
                    if (idx > 0) SalkHairline()
                    EvalCaseRow(caseResult = caseResult, passGreen = passGreen)
                }
            }
        }
    }
}

@Composable
private fun EvalCategoryRow(
    summary: EvalCategorySummary,
    passGreen: Color,
) {
    val c = SalkTheme.colors
    val fraction = (summary.scorePercent / 100.0).toFloat().coerceIn(0f, 1f)
    val barColor = when {
        summary.scorePercent >= 80.0 -> passGreen
        summary.scorePercent >= 50.0 -> c.warning
        else -> c.danger
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = summary.category.displayName,
                style = SalkType.subbody.copy(fontWeight = FontWeight.Medium),
                color = c.inkPrimary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "${summary.passed}/${summary.total} · ${String.format(Locale.US, "%.0f%%", summary.scorePercent)}",
                style = SalkType.captionMedium,
                color = barColor,
            )
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(SalkRadius.pill)),
            color = barColor,
            trackColor = c.surfaceSecondary,
        )
    }
}

@Composable
private fun SpeedMetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = SalkType.caption,
            color = c.inkTertiary,
            maxLines = 1,
        )
        Text(
            text = value,
            style = SalkType.captionMedium.copy(fontWeight = FontWeight.SemiBold),
            color = c.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EvalCaseRow(
    caseResult: EvalCaseResult,
    passGreen: Color,
) {
    val c = SalkTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = if (caseResult.passed) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel,
            contentDescription = if (caseResult.passed) "Passed" else "Failed",
            tint = if (caseResult.passed) passGreen else c.danger,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = caseResult.title,
                style = SalkType.subbody.copy(fontWeight = FontWeight.Medium),
                color = c.inkPrimary,
            )
            Text(
                text = "${caseResult.category.displayName} · ${String.format(Locale.US, "%.1f tok/s", caseResult.decodeTokPerSec)}",
                style = SalkType.caption,
                color = c.inkTertiary,
            )
            if (!caseResult.passed && caseResult.failureReasons.isNotEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                caseResult.failureReasons.forEach { reason ->
                    Text(
                        text = "• $reason",
                        style = SalkType.caption,
                        color = c.danger,
                    )
                }
            }
        }
    }
}

@Composable
private fun EvalChipBadge(
    text: String,
    emphasized: Boolean,
) {
    val c = SalkTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (emphasized) c.accent.copy(alpha = 0.14f) else c.surfaceSecondary)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = SalkType.caption.copy(fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium),
            color = if (emphasized) c.accent else c.inkSecondary,
            maxLines = 1,
            softWrap = false,
        )
    }
}
