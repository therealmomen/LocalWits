package com.localmind.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

/** The height that the dock covers at the bottom of the main screens; zero where there is no dock. */
val LocalDockSpace = compositionLocalOf { 0.dp }

val DockMargin = 12.dp
private val ItemSize = 48.dp
private val DockPadding = 8.dp
val DockSpace = ItemSize + DockPadding * 2 + DockMargin

/** A round bar that floats above the content. */
@Composable
fun FloatingDock(modifier: Modifier = Modifier, items: @Composable RowScope.() -> Unit) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        // Shadows do not show on black.
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.selectableGroup().padding(DockPadding),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = items,
        )
    }
}

/** A circle with an icon, which grows to show its name while it is selected. */
@Composable
fun DockItem(selected: Boolean, onClick: () -> Unit, @DrawableRes icon: Int, label: String) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(if (selected) colors.primaryContainer else colors.primaryContainer.copy(alpha = 0f))
    val content by animateColorAsState(if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant)
    Row(
        Modifier
            .height(ItemSize)
            .widthIn(min = ItemSize)
            .clip(CircleShape)
            .background(container)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), contentDescription = label, tint = content)
        AnimatedVisibility(selected, enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()) {
            Text(
                label,
                // The icon already says it to screen readers.
                Modifier.padding(start = 8.dp, end = 4.dp).clearAndSetSemantics {},
                color = content,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
    }
}
