package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.R
import com.example.core.projection.CarLifeViewportCalculator
import com.example.ui.theme.CockpitIcons
import com.example.ui.theme.vwColors

/**
 * Fixed 4-button system navigation control bar anchored permanently at the bottom edge
 * across all modes (Phone UI, Cockpit Presentation, Shizuku VirtualDisplay, and Mirroring):
 * 1) Микрофон (голосовой ввод / ассистент)
 * 2) Недавние / Меню (`|||`)
 * 3) Домой (`▢`)
 * 4) Назад / Свернуть (`⌄`)
 *
 * Always sits in a dedicated non-overlapping bottom slot (content abuts its top border).
 */
@Composable
fun CarLifeSystemControlBar(
    onMicClick: () -> Unit,
    onRecentsClick: () -> Unit,
    onHomeClick: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    barHeight: Dp = CarLifeViewportCalculator.DEFAULT_CONTROL_BAR_HEIGHT_DP.dp,
    respectNavigationBarInsets: Boolean = false
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .zIndex(10f)
            .testTag("carlife_system_control_bar"),
        color = vw.topBarContainer,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (respectNavigationBarInsets) {
                        Modifier.windowInsetsPadding(
                            WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                        )
                    } else {
                        Modifier
                    }
                )
        ) {
            HorizontalDivider(
                thickness = 1.dp,
                color = vw.topBarDivider
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeight)
                    .background(vw.topBarContainer)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SystemControlBarButton(
                    icon = CockpitIcons.Mic,
                    contentDescription = stringResource(R.string.sys_nav_mic),
                    testTag = "sys_bar_mic_btn",
                    onClick = onMicClick,
                    modifier = Modifier.weight(1f)
                )
                SystemControlBarButton(
                    icon = CockpitIcons.RecentsBars,
                    contentDescription = stringResource(R.string.sys_nav_recents),
                    testTag = "sys_bar_recents_btn",
                    onClick = onRecentsClick,
                    modifier = Modifier.weight(1f)
                )
                SystemControlBarButton(
                    icon = CockpitIcons.NavSquare,
                    contentDescription = stringResource(R.string.sys_nav_home),
                    testTag = "sys_bar_home_btn",
                    onClick = onHomeClick,
                    modifier = Modifier.weight(1f)
                )
                SystemControlBarButton(
                    icon = CockpitIcons.NavCollapseDown,
                    contentDescription = stringResource(R.string.sys_nav_back),
                    testTag = "sys_bar_back_btn",
                    onClick = onBackClick,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun SystemControlBarButton(
    icon: ImageVector,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(testTag),
        color = colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, colorScheme.outline)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = colorScheme.onSurface,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
