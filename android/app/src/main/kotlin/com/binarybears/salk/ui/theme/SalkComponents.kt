package com.binarybears.salk.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class SalkButtonStyle {
    PRIMARY,
    NEUTRAL,
    OUTLINE,
    DANGER,
}

@Composable
fun SalkFilledButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: SalkButtonStyle = SalkButtonStyle.PRIMARY,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val c = SalkTheme.colors
    val container = when (style) {
        SalkButtonStyle.PRIMARY -> c.inkPrimary
        SalkButtonStyle.NEUTRAL -> c.surfaceSecondary
        SalkButtonStyle.OUTLINE -> Color.Transparent
        SalkButtonStyle.DANGER -> c.danger
    }
    val content = when (style) {
        SalkButtonStyle.PRIMARY -> c.onInk
        SalkButtonStyle.NEUTRAL -> c.inkPrimary
        SalkButtonStyle.OUTLINE -> c.inkPrimary
        SalkButtonStyle.DANGER -> c.onAccent
    }
    val border = if (style == SalkButtonStyle.OUTLINE) BorderStroke(1.dp, c.hairline) else null

    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .height(SalkSpace.buttonHeight),
        shape = RoundedCornerShape(SalkRadius.pill),
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = container.copy(alpha = 0.35f),
            disabledContentColor = content.copy(alpha = 0.45f),
        ),
        border = border,
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = SalkType.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SalkQuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = SalkTheme.colors.inkSecondary,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = SalkSpace.touchTarget)
            .clip(RoundedCornerShape(SalkRadius.pill))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = SalkType.subbody.copy(fontWeight = FontWeight.Medium),
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SalkInlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true,
) {
    val c = SalkTheme.colors
    val bg = when {
        destructive -> c.danger.copy(alpha = 0.14f)
        emphasized -> c.inkPrimary
        else -> c.surfaceSecondary
    }
    val fg = when {
        destructive -> c.danger
        emphasized -> c.onInk
        else -> c.inkPrimary
    }
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 36.dp)
            .clip(RoundedCornerShape(SalkRadius.pill))
            .background(bg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = SalkType.captionMedium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SalkIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = SalkTheme.colors.inkPrimary,
    background: Color = Color.Transparent,
    size: Dp = SalkSpace.touchTarget,
    iconSize: Dp = 20.dp,
    enabled: Boolean = true,
) {
    val resolvedBg = if (enabled) background else background.copy(alpha = background.alpha * 0.4f)
    val resolvedTint = if (enabled) tint else tint.copy(alpha = tint.alpha * 0.4f)
    Surface(
        modifier = modifier
            .size(size)
            .semantics { this.contentDescription = contentDescription },
        shape = CircleShape,
        color = resolvedBg,
        contentColor = resolvedTint,
    ) {
        Box(
            modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = resolvedTint,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

@Composable
fun SalkHairline(
    modifier: Modifier = Modifier,
    color: Color = SalkTheme.colors.hairline,
) {
    HorizontalDivider(
        modifier = modifier.fillMaxWidth(),
        thickness = 1.dp,
        color = color,
    )
}

@Composable
fun SalkNoticeCard(
    body: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    isDanger: Boolean = false,
    onDismiss: (() -> Unit)? = null,
    actions: @Composable (() -> Unit)? = null,
) {
    val c = SalkTheme.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(SalkRadius.card),
        color = if (isDanger) c.danger.copy(alpha = 0.10f) else c.surface,
        border = BorderStroke(1.dp, if (isDanger) c.danger.copy(alpha = 0.30f) else c.hairline),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (!title.isNullOrBlank()) {
                        Text(
                            text = title,
                            style = SalkType.subbody.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isDanger) c.danger else c.inkPrimary,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    Text(
                        text = body,
                        style = SalkType.subbody,
                        color = if (isDanger) c.inkPrimary else c.inkSecondary,
                    )
                }
                if (onDismiss != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    SalkIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Dismiss",
                        onClick = onDismiss,
                        tint = c.inkTertiary,
                        size = 32.dp,
                        iconSize = 18.dp,
                    )
                }
            }
            if (actions != null) {
                Spacer(modifier = Modifier.height(12.dp))
                actions()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SalkSheet(
    onDismissRequest: () -> Unit,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = SalkTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = SalkRadius.sheet, topEnd = SalkRadius.sheet),
        containerColor = c.sheet,
        contentColor = c.inkPrimary,
        scrimColor = Color.Black.copy(alpha = 0.52f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = SalkSpace.pageHorizontal)
                .padding(bottom = 24.dp),
        ) {
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    style = SalkType.title,
                    color = c.inkPrimary,
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
            content()
        }
    }
}

@Composable
fun WhyFreeSheet(onDismiss: () -> Unit) {
    val c = SalkTheme.colors
    SalkSheet(onDismissRequest = onDismiss, title = "Why is Salk free?") {
        Text(
            text = "Most AI apps charge a monthly fee because your messages travel to their servers and cost them money every time you ask a question.",
            style = SalkType.body,
            color = c.inkSecondary,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Salk runs entirely on this phone. Once the model files are downloaded, there is no server, no account, no subscription, and no one watching.",
            style = SalkType.body,
            color = c.inkSecondary,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "The app is named after Jonas Salk, who chose not to patent the polio vaccine so everyone could have it.",
            style = SalkType.body,
            color = c.inkSecondary,
        )
        Spacer(modifier = Modifier.height(20.dp))
        SalkFilledButton(text = "Got it", onClick = onDismiss)
    }
}

/** Uneven two-line Solar menu icon matching Salk's quiet chrome. */
@Composable
fun MenuGlyph(
    modifier: Modifier = Modifier,
    color: Color = SalkTheme.colors.inkPrimary,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Box(
            modifier = Modifier
                .width(19.dp)
                .height(1.8.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(color),
        )
        Box(
            modifier = Modifier
                .width(13.dp)
                .height(1.8.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(color),
        )
    }
}

@Composable
fun SalkSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title.uppercase(),
        style = SalkType.overline,
        color = SalkTheme.colors.inkTertiary,
        modifier = modifier.padding(top = 8.dp, bottom = 8.dp),
    )
}

@Composable
fun SalkCardContainer(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = SalkTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(SalkRadius.card))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(SalkRadius.card)),
        content = content,
    )
}
