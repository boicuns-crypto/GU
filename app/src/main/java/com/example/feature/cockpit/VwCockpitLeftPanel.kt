package com.example.feature.cockpit

import android.view.Display
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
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
import com.example.ui.theme.CockpitTheme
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
    displayWidthPx <= 0 -> VW_LEFT_PANEL_WIDTH_PX
    displayWidthPx > 1440 -> kotlin.math.round((displayWidthPx * VW_LEFT_PANEL_WIDTH_PX.toFloat()) / 1280f)
        .toInt()
        .coerceIn(VW_LEFT_PANEL_WIDTH_PX, 420)
    displayWidthPx >= 1150 -> VW_LEFT_PANEL_WIDTH_PX
    displayWidthPx >= 960 -> 220
    else -> 190
}

/**
 * Resolves the VW MIB3 Left Panel width in DP:
 * - On Head Unit displays (`density <= 1.5f` on phone/standard HU, or `<= 2.25f` when [isHeadUnitDisplay] is true for `1920×1080 @ 300 dpi`),
 *   converts the exact pixel contract from [computeVwLeftPanelWidthPx] (`250 px` on `1280×720`) so Shizuku freeform bounds match pixel-for-pixel.
 * - On high-DPI phone displays (`density > maxHuDensity`), computes a responsive DP width (`212..250 dp`)
 *   so the left sidebar is never crushed to ~70–85 dp.
 */
fun resolveCockpitLeftPanelWidthDp(
    maxWidthDp: Float,
    density: Float,
    isHeadUnitDisplay: Boolean = false
): Float {
    val safeDensity = density.coerceAtLeast(1f)
    val safeMaxWidthDp = maxWidthDp.coerceAtLeast(320f)
    val maxHuDensity = if (isHeadUnitDisplay) 2.25f else 1.5f
    return if (safeDensity <= maxHuDensity) {
        val widthPx = (safeMaxWidthDp * safeDensity).toInt().coerceAtLeast(1)
        computeVwLeftPanelWidthPx(widthPx) / safeDensity
    } else {
        (safeMaxWidthDp * 0.28f).coerceIn(212f, 250f)
    }
}

/**
 * Permanent Volkswagen MIB3 Left Sidebar (`250.dp` wide out of `1280.dp`) shared across:
 * 1. Standard Cockpit mode (`Presentation`, right pane switches between App Grid and Yandex Maps WebView).
 * 2. Cockpit + Shizuku mode (rendered inside `Presentation` on Launcher Grid AND inside
 *    `ShizukuLeftPanelOverlay` floating on `x = 0..panelWidth` above Yandex Navigator).
 *
 * Adapts smoothly to all Head Unit resolutions (`800×480`, `1024×600`, `1280×720`, `1920×1080`)
 * and compact phone landscape heights without text ellipsis or media button overlaps.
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
    selectedTab: Int? = null,
    onSelectTab: ((Int) -> Unit)? = null,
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
            val showSectionTabs = !isFloatingOverlay && onSelectTab != null && selectedTab != null
            val isCompactHeight = maxHeight < if (showSectionTabs) 560.dp else 500.dp
            val isVeryCompactHeight = maxHeight < 420.dp
            val isNarrowPanel = panelWidthDp < 235
            val outerPadH = if (isNarrowPanel) 8.dp else 10.dp
            val outerPadV = if (isCompactHeight) 8.dp else 10.dp
            val blockGap = if (isVeryCompactHeight) 4.dp else if (isCompactHeight) 6.dp else 8.dp
            val clockSize = when {
                isVeryCompactHeight -> 24.sp
                isCompactHeight -> 26.sp
                else -> 32.sp
            }
            val themeBtnSize = if (isCompactHeight) 44.dp else 48.dp
            val navKeyHeight = when {
                isNarrowPanel -> 46.dp
                isCompactHeight -> 44.dp
                else -> 48.dp
            }

            val stretchMediaWidget = !isCompactHeight && !isVeryCompactHeight

            Column(
                modifier = if (stretchMediaWidget) {
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = outerPadH, vertical = outerPadV)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = maxHeight)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = outerPadH, vertical = outerPadV)
                },
                verticalArrangement = if (stretchMediaWidget) Arrangement.Top else Arrangement.SpaceBetween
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
                                fontSize = if (isNarrowPanel && !isCompactHeight) 28.sp else clockSize,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 6.dp)
                                .testTag("dock_clock_text")
                        )

                        IconButton(
                            onClick = {
                                if (vw.isDark) {
                                    ThemePreferences.setCockpitTheme(CockpitTheme.VW_DAYLIGHT, context)
                                    ThemePreferences.setThemeMode(ThemeMode.LIGHT, context)
                                } else {
                                    ThemePreferences.setCockpitTheme(CockpitTheme.VW_DARK_COCKPIT, context)
                                    ThemePreferences.setThemeMode(ThemeMode.DARK, context)
                                }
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
                            horizontalArrangement = Arrangement.spacedBy(if (isNarrowPanel) 6.dp else 8.dp)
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
                            keyHeight = if (isCompactHeight) 46.dp else 48.dp,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // 2b. Workspace Launcher + compact Settings Gear icon («Подключение» moved inside Settings)
                    if (showSectionTabs) {
                        val tabHeight = if (isCompactHeight) 38.dp else 42.dp
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("left_panel_section_tabs"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            VwLeftSectionTabRow(
                                label = "Лаунчер",
                                icon = CockpitIcons.AppsGrid,
                                selected = selectedTab == 0,
                                rowHeight = tabHeight,
                                testTag = "nav_app_launcher",
                                onClick = { onSelectTab(0) },
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                modifier = Modifier
                                    .size(tabHeight.coerceAtLeast(42.dp))
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onSelectTab(2) }
                                    .testTag("nav_settings"),
                                color = if (selectedTab == 2) colorScheme.primaryContainer else colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (selectedTab == 2) colorScheme.primary else colorScheme.outline
                                )
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = "Настройки",
                                        tint = if (selectedTab == 2) colorScheme.primary else colorScheme.onSurface,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(if (isCompactHeight) 8.dp else 10.dp))

                // 3. Bottom block: VW MIB3 Music Player Widget stretched neatly into remaining space
                VwCompactMediaPlayerWidget(
                    mediaState = mediaState,
                    onPlayPause = onPlayPause,
                    onNextTrack = onNextTrack,
                    onPreviousTrack = onPreviousTrack,
                    onRequestNotificationAccess = onRequestNotificationAccess,
                    showGrantAccessCta = !isFloatingOverlay && !mediaState.hasNotificationAccess,
                    compact = isCompactHeight,
                    extraNarrow = isNarrowPanel,
                    stretchToFillHeight = stretchMediaWidget,
                    modifier = if (stretchMediaWidget) Modifier.weight(1f) else Modifier
                )
            }
        }
    }
}

@Composable
private fun VwLeftSectionTabRow(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    rowHeight: Dp,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val containerColor = if (selected) colorScheme.primaryContainer else colorScheme.surfaceVariant
    val contentColor = if (selected) colorScheme.onPrimaryContainer else colorScheme.onSurface
    val borderColor = if (selected) colorScheme.primary else colorScheme.outline

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = rowHeight)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        color = containerColor,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) colorScheme.primary else contentColor,
                modifier = Modifier.size(17.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = contentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip
            )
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

    Surface(
        modifier = modifier
            .heightIn(min = keyHeight)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        color = containerColor,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, borderColor)
    ) {
        if (extraNarrow && compact) {
            // Stack icon above label on narrow sidebars (e.g. 200dp at 200dpi) so «Домой» / «Назад» never truncate
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = contentColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = contentColor,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            val innerPadH = if (compact) 6.dp else 8.dp
            val iconSize = if (compact) 16.dp else 18.dp
            val iconGap = if (compact) 4.dp else 6.dp
            val textSize = if (compact) 12.sp else 13.5.sp

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(keyHeight)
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
    extraNarrow: Boolean = false,
    stretchToFillHeight: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors
    val coverSize = when {
        compact || extraNarrow -> 34.dp
        stretchToFillHeight -> 48.dp
        else -> 40.dp
    }
    val visualSideBtnSize = if (compact || extraNarrow) 38.dp else 44.dp
    val visualPlayBtnSize = if (compact || extraNarrow) 42.dp else 48.dp

    val ambientStrength by animateFloatAsState(
        targetValue = if (mediaState.isPlaying) 1f else 0f,
        animationSpec = tween(durationMillis = 800, easing = FastOutSlowInEasing),
        label = "vw_media_card_ambient_strength"
    )
    val cardBorderColor = lerp(
        colorScheme.outline,
        vw.ambientLightPrimary.copy(alpha = 0.58f),
        ambientStrength
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (stretchToFillHeight) Modifier.fillMaxHeight() else Modifier)
            .testTag("vw_media_player_widget"),
        color = colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, cardBorderColor)
    ) {
        Column(
            modifier = if (stretchToFillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth()
        ) {
            // Subtle calm VW ambient music light bar with smooth fade-out when paused
            VwAmbientMusicBar(
                isPlaying = mediaState.isPlaying,
                modifier = Modifier.fillMaxWidth()
            )

            Column(
                modifier = if (stretchToFillHeight) {
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = if (extraNarrow) 8.dp else 10.dp, vertical = 12.dp)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (compact || extraNarrow) 8.dp else 10.dp, vertical = if (compact) 8.dp else 10.dp)
                },
                verticalArrangement = if (stretchToFillHeight) {
                    Arrangement.SpaceBetween
                } else {
                    Arrangement.spacedBy(if (compact) 6.dp else 8.dp)
                }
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
                                modifier = Modifier.size(if (compact) 18.dp else 20.dp)
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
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
                                fontSize = if (compact || extraNarrow) 12.sp else 13.5.sp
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

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(colorScheme.outline.copy(alpha = 0.4f))
                )

                // 3 non-overlapping circular transport buttons: 48dp min touch boxes holding cleanly separated circular pills
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onPreviousTrack)
                            .testTag("media_prev_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(visualSideBtnSize)
                                .clip(CircleShape)
                                .background(colorScheme.surface)
                                .border(1.dp, colorScheme.outline, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = CockpitIcons.SkipPrevious,
                                contentDescription = "Предыдущий трек",
                                tint = colorScheme.onSurface,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onPlayPause)
                            .testTag("media_play_pause_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(visualPlayBtnSize)
                                .clip(CircleShape)
                                .background(colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (mediaState.isPlaying) CockpitIcons.Pause else Icons.Default.PlayArrow,
                                contentDescription = "Воспроизвести или пауза",
                                tint = colorScheme.onPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onNextTrack)
                            .testTag("media_next_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(visualSideBtnSize)
                                .clip(CircleShape)
                                .background(colorScheme.surface)
                                .border(1.dp, colorScheme.outline, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = CockpitIcons.SkipNext,
                                contentDescription = "Следующий трек",
                                tint = colorScheme.onSurface,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Calm, non-flashing VW ambient music strip («ненавязчивая светомузыка») that smoothly pulses
 * softly between steel/cool accents during playback and fades cleanly out on pause.
 */
@Composable
internal fun VwAmbientMusicBar(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = 3.dp
) {
    val colorScheme = MaterialTheme.colorScheme
    val vw = MaterialTheme.vwColors
    val activeAlpha by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = tween(durationMillis = 850, easing = FastOutSlowInEasing),
        label = "vw_ambient_fade"
    )
    val infiniteTransition = rememberInfiniteTransition(label = "vw_ambient_sweep")
    val wave by infiniteTransition.animateFloat(
        initialValue = 0.15f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "vw_ambient_wave"
    )

    val restColor = colorScheme.outline.copy(alpha = 0.35f)
    val softGlowA = lerp(restColor, vw.ambientLightPrimary.copy(alpha = 0.42f + 0.25f * wave), activeAlpha)
    val softGlowB = lerp(restColor, vw.ambientLightSecondary.copy(alpha = 0.55f + 0.25f * (1f - wave)), activeAlpha)
    val softGlowC = lerp(restColor, vw.ambientLightPrimary.copy(alpha = 0.35f + 0.20f * wave), activeAlpha)

    Box(
        modifier = modifier
            .height(height)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(softGlowA, softGlowB, softGlowC)
                )
            )
            .testTag("vw_ambient_music_bar")
    )
}
