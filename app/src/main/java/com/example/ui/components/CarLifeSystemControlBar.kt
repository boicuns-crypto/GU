package com.example.ui.components

import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import com.example.ui.theme.CockpitIcons
import com.example.ui.theme.vwColors

/**
 * Launches system voice input / assistant safely from any UI surface (Phone, Cockpit, Shizuku).
 * Returns `true` if a voice command or speech recognizer activity handled the intent.
 */
fun launchSystemVoiceAssistant(context: Context): Boolean {
    val appCtx = context.applicationContext ?: context
    val intents = listOf(
        Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        Intent(RecognizerIntent.ACTION_WEB_SEARCH).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
    for (intent in intents) {
        val started = runCatching {
            appCtx.startActivity(intent)
            true
        }.getOrDefault(false)
        if (started) return true
    }
    return false
}

/**
 * Fixed, non-overlapping 4-button system navigation bar pinned across all modes:
 * 1) Микрофон (голосовой ввод / ассистент)
 * 2) Недавние / Меню (`|||`)
 * 3) Домой (`▢`)
 * 4) Назад / Свернуть (`⌄`)
 *
 * Uses calm neutral tokens from [MaterialTheme.colorScheme] and [MaterialTheme.vwColors]
 * and reserves a fixed [barHeight] so working content abuts its top border without overlap.
 */
@Composable
fun CarLifeSystemControlBar(
    onMicClick: () -> Unit,
    onRecentsClick: () -> Unit,
    onHomeClick: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    barHeight: Dp = 56.dp,
    respectSystemBottomInsets: Boolean = false
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

    val insetsModifier = if (respectSystemBottomInsets) {
        Modifier.windowInsetsPadding(
            WindowInsets.safeDrawing.only(
                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
            )
        )
    } else {
        Modifier
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .zIndex(50f)
            .testTag("system_control_bar"),
        color = vw.topBarContainer,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(insetsModifier)
        ) {
            HorizontalDivider(
                thickness = 1.dp,
                color = vw.topBarDivider
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeight)
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SystemControlNavButton(
                    icon = CockpitIcons.Mic,
                    contentDescription = stringResource(R.string.sys_nav_mic),
                    testTag = "system_nav_mic_btn",
                    onClick = onMicClick,
                    modifier = Modifier.weight(1f)
                )
                SystemControlNavButton(
                    icon = CockpitIcons.RecentsBars,
                    contentDescription = stringResource(R.string.sys_nav_recents),
                    testTag = "system_nav_recents_btn",
                    onClick = onRecentsClick,
                    modifier = Modifier.weight(1f)
                )
                SystemControlNavButton(
                    icon = CockpitIcons.NavSquare,
                    contentDescription = stringResource(R.string.sys_nav_home),
                    testTag = "system_nav_home_btn",
                    onClick = onHomeClick,
                    modifier = Modifier.weight(1f)
                )
                SystemControlNavButton(
                    icon = CockpitIcons.NavCollapseDown,
                    contentDescription = stringResource(R.string.sys_nav_back),
                    testTag = "system_nav_back_btn",
                    onClick = onBackClick,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun SystemControlNavButton(
    icon: ImageVector,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .heightIn(min = 48.dp)
            .widthIn(min = 56.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .widthIn(min = 64.dp, max = 120.dp)
                .heightIn(min = 44.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .testTag(testTag),
            shape = RoundedCornerShape(12.dp),
            color = colorScheme.surfaceVariant.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.7f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colorScheme.surfaceVariant.copy(alpha = 0.2f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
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
}
