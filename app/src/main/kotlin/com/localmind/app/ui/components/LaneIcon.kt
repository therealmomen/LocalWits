package com.localmind.app.ui.components

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.localmind.app.R
import com.localmind.app.ui.theme.laneColor

/** A phone or a cloud: who answers. */
@Composable
fun LaneIcon(online: Boolean, modifier: Modifier = Modifier, tint: Color = laneColor(online)) =
    Icon(painterResource(if (online) R.drawable.ic_cloud else R.drawable.ic_smartphone), stringResource(if (online) R.string.online else R.string.on_this_phone), modifier, tint)
