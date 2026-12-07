package com.example.feature.cockpit

import android.view.Display
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.CockpitIcons
import com.example.ui.theme.ThemeMode
import com.example.ui.theme.ThemePreferences
import com.example.ui.theme.vwColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Exact width of the permanent VW MIB3 Left Panel in `1280×720 @ 160 dpi` coordinates (`250 px == 250 dp`).
 */
const val VW_LEFT_PANEL_WIDTH_PX = 250

/**
 * Computes the VW MIB3 Left Panel width for the given display width:
 * - At `1280×720` (and any width `>= 1150`): returns strictly [VW_LEFT_PANEL_WIDTH_PX] (`250 px`).
 * - At `1024×800` / `1024×600` (`960..1149 px`): returns `220 px` (`78%` left for Navigator).
 * - At `800×480` (`< 960 px`): returns `190 px` (`76%` left for Navigator instead of 31.25% occupied by 250px).
 */
fun computeVwLeftPanelWidthPx(displayWidthPx: Int): Int = when {
    displayWidthPx <= 0 || displayWidthPx >= 1150 -> VW_LEFT_PANEL_WIDTH_PX
    displayWidthPx >= 960 -> 220
    else -> 190
}

/**
 * Permanent Volkswagen MIB3 Left Sidebar (`250.dp` wide out of `1280.dp`) shared across:
 * 1. Standard Cockpit mode (`Presentation`, right pane switches between 4×3 Grid and Yandex Maps WebView).
 * 2. Cockpit + Shizuku mode (rendered inside `Presentation` on Launcher Grid AND inside
 *    `ShizukuLeftPanelOverlay` floating on `x = 0..panelWidth` above Yandex Navigator / 2GIS).
 *
 * Adapts smoothly to both `1280×720` Head Unit height and compact phone landscape / `800×480` heights
 * without text ellipsis on «Домой» / «Назад» or media button overlaps.
 */
@Composable
fun VwCockpitLeftPanel(
    virtualDisplayId: Int,
    mediaState: MediaState,
    isMapActive: Boolean,
    onHomeClick: () -> Unit,
    onBackClick: () -> Unit,
    onMapClick: () -> Unit,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    onRequestNotificationAccess: () -> Unit = {},
    isFloatingOverlay: Boolean = false,
    panelWidthDp: Int = VW_LEFT_PANEL_WIDTH_PX,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors

    var currentTime by remember { mutableStateOf("12:00") }
    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            currentTime = fmt.format(Date())
            delay(10_000L)
        }
    }

    val panelShape = if (isFloatingOverlay) {
        RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)
    } else {
        RoundedCornerShape(14.dp)
    }

    Card(
        modifier = modifier
            .width(panelWidthDp.dp)
            .fillMaxHeight()
            .testTag("vw_cockpit_left_panel"),
        shape = panelShape,
        colors = CardDefaults.cardColors(containerColor = colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, colorScheme.outline)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isCompactHeight = maxHeight < 520.dp
            val isVeryCompactHeight = maxHeight < 410.dp
            val isNarrowPanel = panelWidthDp < 225
            val outerPadH = if (isNarrowPanel) 6.dp else 10.dp
            val outerPadV = if (isCompactHeight) 8.dp else 12.dp
            val blockGap = if (isCompactHeight) 6.dp else 8.dp
            val clockSize = when {
                isVeryCompactHeight -> 24.sp
                isCompactHeight -> 28.sp
                else -> 34.sp
            }
            val themeBtnSize = if (isCompactHeight) 40.dp else 48.dp
            val navKeyHeight = if (isCompactHeight) 42.dp else 48.dp

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = maxHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = outerPadH, vertical = outerPadV),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // 1. Top block: Crisp tabular clock + Day/Night button, with JETTA Connect badge underneath
                Column(verticalArrangement = Arrangement.spacedBy(blockGap)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = currentTime,
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontSize = clockSize,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = colorScheme.onSurface,
                            modifier = Modifier.testTag("dock_clock_text")
                        )

                        IconButton(
                            onClick = {
                                val nextMode = if (vw.isDark) ThemeMode.LIGHT else ThemeMode.DARK
                                ThemePreferences.setThemeMode(nextMode, context)
                            },
                            modifier = Modifier
                                .size(themeBtnSize)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colorScheme.surfaceVariant)
                                .border(1.dp, colorScheme.outline, RoundedCornerShape(10.dp))
                                .testTag("dock_theme_toggle_button")
                        ) {
                            Icon(
                                imageVector = if (vw.isDark) CockpitIcons.LightMode else CockpitIcons.DarkMode,
                                contentDescription = if (vw.isDark) "Переключить на дневную тему" else "Переключить на ночную тему",
                                tint = colorScheme.primary,
                                modifier = Modifier.size(if (isCompactHeight) 18.dp else 20.dp)
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier.testTag("dock_brand_badge"),
                        color = colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, colorScheme.outline)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (virtualDisplayId != Display.DEFAULT_DISPLAY) {
                                            vw.statusActiveDot
                                        } else {
                                            vw.accentBlue
                                        }
                                    )
                            )
                            Text(
                                text = "JETTA Connect",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.5.sp
                                ),
                                color = colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Thin VW Electric Blue accent line
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(
                                        vw.accentBlue,
                                        vw.accentBlue.copy(alpha = 0.14f)
                                    )
                                )
                            )
                    )

                    // 2. Navigation Keys: «Домой», «Назад», «Карта»
                    Column(verticalArrangement = Arrangement.spacedBy(blockGap)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(if (isNarrowPanel) 4.dp else 6.dp)
                        ) {
                            VwDockNavKey(
                                label = "Домой",
                                icon = CockpitIcons.Home,
                                active = !isMapActive,
                                testTag = "dock_home_button",
                                onClick = onHomeClick,
                                compact = true,
                                extraNarrow = isNarrowPanel,
                                keyHeight = navKeyHeight,
                                modifier = Modifier.weight(1f)
                            )
                            VwDockNavKey(
                                label = "Назад",
                                icon = CockpitIcons.ArrowBack,
                                active = false,
                                testTag = "dock_back_button",
                                onClick = onBackClick,
                                compact = true,
                                extraNarrow = isNarrowPanel,
                                keyHeight = navKeyHeight,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        VwDockNavKey(
                            label = if (isMapActive) "Карта • Активна" else "Карта",
                            icon = CockpitIcons.Map,
                            active = isMapActive,
                            testTag = "dock_map_button",
                            onClick = onMapClick,
                            compact = false,
                            keyHeight = navKeyHeight,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Spacer(modifier = Modifier.height(blockGap))

                // 3. Bottom block: Compact VW MIB3 Music Player Widget (never collides with top block)
                VwCompactMediaPlayerWidget(
                    mediaState = mediaState,
                    onPlayPause = onPlayPause,
                    onNextTrack = onNextTrack,
                    onPreviousTrack = onPreviousTrack,
                    onRequestNotificationAccess = onRequestNotificationAccess,
                    showGrantAccessCta = !isFloatingOverlay && !mediaState.hasNotificationAccess,
                    compact = isCompactHeight
                )
            }
        }
    }
}

@Composable
internal fun VwDockNavKey(
    label: String,
    icon: ImageVector,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit,
    compact: Boolean = false,
    extraNarrow: Boolean = false,
    keyHeight: Dp = 48.dp,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val containerColor = if (active) colorScheme.primary else colorScheme.surfaceVariant
    val contentColor = if (active) colorScheme.onPrimary else colorScheme.onSurface
    val borderColor = if (active) colorScheme.primary else colorScheme.outline
    val innerPadH = when {
        extraNarrow -> 2.dp
        compact -> 4.dp
        else -> 8.dp
    }
    val iconSize = when {
        extraNarrow -> 13.dp
        compact -> 15.dp
        else -> 18.dp
    }
    val iconGap = when {
        extraNarrow -> 2.dp
        compact -> 4.dp
        else -> 6.dp
    }
    val textSize = when {
        extraNarrow -> 11.sp
        compact -> 12.sp
        else -> 13.5.sp
    }

    Surface(
        modifier = modifier
            .height(keyHeight)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        color = containerColor,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = innerPadH),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(iconSize)
            )
            Spacer(modifier = Modifier.width(iconGap))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = FontFamily.SansSerif,
                    fontSize = textSize,
                    letterSpacing = if (extraNarrow) (-0.2).sp else 0.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Compact VW MIB3 Music Player widget with album cover / music note, marquee track title & artist,
 * and three driving-safe transport buttons (`⏮`, `⏯`, `⏭`) that stay cleanly separated from metadata.
 */
@Composable
fun VwCompactMediaPlayerWidget(
    mediaState: MediaState,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    onRequestNotificationAccess: () -> Unit = {},
    showGrantAccessCta: Boolean = false,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors
    val coverSize = if (compact) 36.dp else 42.dp
    val sideBtnSize = if (compact) 42.dp else 48.dp
    val playBtnSize = if (compact) 46.dp else 52.dp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("vw_media_player_widget"),
        color = colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colorScheme.outline)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Signature VW MIB3 top accent stripe
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(if (mediaState.isPlaying) colorScheme.primary else colorScheme.outline)
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = if (compact) 8.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Mini album art or Music Note fallback
                    Box(
                        modifier = Modifier
                            .size(coverSize)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colorScheme.surface)
                            .border(1.dp, colorScheme.outline, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        val bmp = mediaState.albumArt
                        if (bmp != null && !bmp.isRecycled) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Обложка трека",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Icon(
                                imageVector = CockpitIcons.MusicNote,
                                contentDescription = "Медиаплеер",
                                tint = colorScheme.primary,
                                modifier = Modifier.size(if (compact) 18.dp else 22.dp)
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = mediaState.playerAppTitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = vw.accentBlue,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = mediaState.title,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontFamily = FontFamily.SansSerif,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = if (compact) 12.5.sp else 14.sp
                            ),
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            modifier = Modifier
                                .fillMaxWidth()
                                .basicMarquee(iterations = Int.MAX_VALUE)
                        )
                        Text(
                            text = mediaState.artist,
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier
                                .fillMaxWidth()
                                .basicMarquee(iterations = Int.MAX_VALUE)
                        )
                    }
                }

                if (showGrantAccessCta) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onRequestNotificationAccess)
                            .testTag("grant_media_notif_btn"),
                        color = vw.warningContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "Включить доступ к плееру",
                            style = MaterialTheme.typography.labelSmall,
                            color = vw.onWarningContainer,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 5.dp, horizontal = 6.dp)
                        )
                    }
                }

                // 3 non-overlapping circular transport buttons strictly aligned inside card width
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = onPreviousTrack,
                        modifier = Modifier
                            .size(sideBtnSize)
                            .testTag("media_prev_button"),
                        shape = CircleShape,
                        color = colorScheme.surface,
                        border = BorderStroke(1.dp, colorScheme.outline)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = CockpitIcons.SkipPrevious,
                                contentDescription = "Предыдущий трек",
                                tint = colorScheme.onSurface,
                                modifier = Modifier.size(if (compact) 18.dp else 22.dp)
                            )
                        }
                    }

                    Surface(
                        onClick = onPlayPause,
                        modifier = Modifier
                            .size(playBtnSize)
                            .testTag("media_play_pause_button"),
                        shape = CircleShape,
                        color = colorScheme.primary
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (mediaState.isPlaying) CockpitIcons.Pause else Icons.Default.PlayArrow,
                                contentDescription = "Воспроизвести или пауза",
                                tint = colorScheme.onPrimary,
                                modifier = Modifier.size(if (compact) 22.dp else 26.dp)
                            )
                        }
                    }

                    Surface(
                        onClick = onNextTrack,
                        modifier = Modifier
                            .size(sideBtnSize)
                            .testTag("media_next_button"),
                        shape = CircleShape,
                        color = colorScheme.surface,
                        border = BorderStroke(1.dp, colorScheme.outline)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = CockpitIcons.SkipNext,
                                contentDescription = "Следующий трек",
                                tint = colorScheme.onSurface,
                                modifier = Modifier.size(if (compact) 18.dp else 22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
