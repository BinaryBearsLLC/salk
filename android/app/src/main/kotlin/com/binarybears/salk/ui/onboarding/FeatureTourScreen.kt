package com.binarybears.salk.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AirplanemodeActive
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.binarybears.salk.core.sun.SunMode
import com.binarybears.salk.ui.theme.SalkFilledButton
import com.binarybears.salk.ui.theme.SalkHairline
import com.binarybears.salk.ui.theme.SalkRadius
import com.binarybears.salk.ui.theme.SalkSpace
import com.binarybears.salk.ui.theme.SalkTheme
import com.binarybears.salk.ui.theme.SalkType
import com.binarybears.salk.ui.theme.SunView
import com.binarybears.salk.ui.theme.rememberSalkHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class TourSlide(
    val overline: String,
    val title: String,
    val body: String,
)

private val TOUR_SLIDES = listOf(
    TourSlide(
        overline = "100% ON THIS PHONE",
        title = "Private AI, even in Airplane Mode",
        body = "Your chats, voice, and memory run locally on your phone with zero cloud servers and zero tracking.",
    ),
    TourSlide(
        overline = "VOICE & PRELOAD",
        title = "Instant Read Aloud & Voice Preview",
        body = "Tap Read aloud to hear any answer. While Salk warms up its voice, you'll see a yellow Loading pill—or enable Startup preload and preview every voice in Settings.",
    ),
    TourSlide(
        overline = "OPT-IN LIVE DATA",
        title = "Web search only when you allow it",
        body = "When a question needs live facts, Salk asks with a compact pop-up: Allow once, Always allow, or Keep offline. Only the query is sent over HTTPS.",
    ),
    TourSlide(
        overline = "MEMORY, KNOWLEDGE & TAGS",
        title = "Personal memory, offline manuals & tags",
        body = "Salk organizes lasting details into inspectable sections and lets you import offline PDF or text Knowledge packs in Settings. Long-press any chat in the sidebar to assign a project, color, and icon.",
    ),
    TourSlide(
        overline = "SSD CONTEXT & BACKGROUND",
        title = "Longer chats & background replies",
        body = "When Disk-assisted context is active, a small disk icon appears under Salk so longer chats use flash storage safely. Switch apps mid-reply and Salk notifies you locally when ready.",
    ),
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FeatureTourScreen(
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = SalkTheme.colors
    val haptics = rememberSalkHaptics()
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { TOUR_SLIDES.size })

    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage > 0) {
            haptics.tick()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.canvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = SalkSpace.pageHorizontal, vertical = 14.dp),
    ) {
        // Top Skip bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "QUICK TOUR",
                style = SalkType.overline,
                color = c.inkTertiary,
            )
            TextButton(
                onClick = {
                    haptics.tap()
                    onFinish()
                },
            ) {
                Text(text = "Skip", style = SalkType.bodyMedium, color = c.inkSecondary)
            }
        }

        // Animated Pager
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) { page ->
            val slide = TOUR_SLIDES[page]
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(230.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    when (page) {
                        0 -> OfflinePreviewVisual()
                        1 -> ReadAloudPreviewVisual()
                        2 -> WebSearchPreviewVisual()
                        3 -> MemoryAndTagsPreviewVisual()
                        else -> DiskAndBackgroundPreviewVisual()
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
                Text(
                    text = slide.overline,
                    style = SalkType.overline,
                    color = c.accent,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = slide.title,
                    style = SalkType.display,
                    color = c.inkPrimary,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = slide.body,
                    style = SalkType.body,
                    color = c.inkSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }

        // Animated page indicator dots
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(TOUR_SLIDES.size) { index ->
                val selected = pagerState.currentPage == index
                val width by animateDpAsState(
                    targetValue = if (selected) 24.dp else 7.dp,
                    animationSpec = tween(260),
                    label = "tour_dot_width",
                )
                val color by animateColorAsState(
                    targetValue = if (selected) c.accent else c.surfaceSecondary,
                    animationSpec = tween(260),
                    label = "tour_dot_color",
                )
                Box(
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .height(7.dp)
                        .width(width)
                        .clip(CircleShape)
                        .background(color),
                )
            }
        }

        val isLast = pagerState.currentPage == TOUR_SLIDES.lastIndex
        SalkFilledButton(
            text = if (isLast) "Start using Salk" else "Next",
            onClick = {
                if (isLast) {
                    haptics.confirm()
                    onFinish()
                } else {
                    haptics.tap()
                    scope.launch {
                        pagerState.animateScrollToPage(pagerState.currentPage + 1)
                    }
                }
            },
        )
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun OfflinePreviewVisual() {
    val c = SalkTheme.colors
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SunView(
            mode = SunMode.IDLE,
            modifier = Modifier.size(136.dp),
            accessibilityLabel = "Salk solar emblem",
        )
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(SalkRadius.pill))
                .background(c.surface)
                .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.pill))
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.AirplanemodeActive,
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Offline · On this phone",
                style = SalkType.captionMedium,
                color = c.inkPrimary,
            )
        }
    }
}

@Composable
private fun ReadAloudPreviewVisual() {
    val c = SalkTheme.colors
    var phase by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_400L)
            phase = (phase + 1) % 3
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(SalkRadius.card))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "“Personal intelligence should run right on your own silicon.”",
            style = SalkType.subbody,
            color = c.inkPrimary,
        )
        AnimatedContent(
            targetState = phase,
            transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(200)) },
            label = "tour_read_aloud_phase",
        ) { step ->
            when (step) {
                0 -> Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(SalkRadius.pill))
                        .background(c.surfaceSecondary)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = null,
                        tint = c.inkSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                    Text("Read aloud", style = SalkType.captionMedium, color = c.inkSecondary)
                }
                1 -> Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(SalkRadius.pill))
                        .background(c.warningSurface)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    CircularProgressIndicator(
                        color = c.warning,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(13.dp),
                    )
                    Text("Loading", style = SalkType.captionMedium, color = c.warning)
                }
                else -> Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(SalkRadius.pill))
                        .background(c.accent.copy(alpha = 0.16f))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = null,
                        tint = c.accent,
                        modifier = Modifier.size(15.dp),
                    )
                    Text("Stop reading", style = SalkType.captionMedium, color = c.accent)
                }
            }
        }
    }
}

@Composable
private fun WebSearchPreviewVisual() {
    val c = SalkTheme.colors
    var activeBtn by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_300L)
            activeBtn = (activeBtn + 1) % 3
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(SalkRadius.card))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card))
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Public,
            contentDescription = null,
            tint = c.accent,
            modifier = Modifier.size(22.dp),
        )
        Text("Allow web search?", style = SalkType.sectionTitle, color = c.inkPrimary)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("Allow once", "Always", "Offline").forEachIndexed { idx, label ->
                val highlighted = activeBtn == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(SalkRadius.pill))
                        .background(if (highlighted) c.inkPrimary else c.surfaceSecondary)
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = SalkType.captionMedium,
                        color = if (highlighted) c.onInk else c.inkSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoryAndTagsPreviewVisual() {
    val c = SalkTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(SalkRadius.card))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("PREFERENCES · MEMORY", style = SalkType.overline, color = c.inkTertiary)
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = null,
                tint = c.danger,
                modifier = Modifier.size(16.dp),
            )
        }
        Text("Prefers concise answers & dark theme", style = SalkType.subbody, color = c.inkPrimary)
        SalkHairline()
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val slate = if (c.isDark) Color(0xFF5B9BD5) else Color(0xFF336B9E)
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(slate.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Code,
                    contentDescription = null,
                    tint = slate,
                    modifier = Modifier.size(15.dp),
                )
            }
            Column {
                Text("Architecture notes", style = SalkType.subbody.copy(fontWeight = FontWeight.Medium), color = c.inkPrimary)
                Text("Work · Long-press to tag", style = SalkType.caption, color = slate)
            }
        }
    }
}

@Composable
private fun DiskAndBackgroundPreviewVisual() {
    val c = SalkTheme.colors
    var showNotif by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_800L)
            showNotif = (showNotif + 1) % 2
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Discreet top-bar preview showing the small SSD disk icon
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(SalkRadius.card))
                .background(c.surface)
                .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card))
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Salk", style = SalkType.sectionTitle, color = c.inkPrimary)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text("On this phone", style = SalkType.caption, color = c.inkTertiary)
                Icon(
                    imageVector = Icons.Rounded.Storage,
                    contentDescription = "Disk-assisted context active",
                    tint = c.accent,
                    modifier = Modifier.size(13.dp),
                )
            }
        }

        // Local background reply notification preview
        AnimatedContent(
            targetState = showNotif,
            transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(240)) },
            label = "tour_bg_notif",
        ) { state ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(SalkRadius.card))
                    .background(c.surface)
                    .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.NotificationsActive,
                    contentDescription = null,
                    tint = if (state == 1) c.accent else c.inkTertiary,
                    modifier = Modifier.size(20.dp),
                )
                Column {
                    Text(
                        text = if (state == 1) "Reply ready · Local notification" else "Salk is finishing your reply…",
                        style = SalkType.captionMedium,
                        color = c.inkPrimary,
                    )
                    Text(
                        text = if (state == 1) "Tap to jump straight back to your answer" else "Keeps working privately in the background",
                        style = SalkType.caption,
                        color = c.inkSecondary,
                    )
                }
            }
        }
    }
}
