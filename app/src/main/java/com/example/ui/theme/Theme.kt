package com.example.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User-selectable appearance mode applied synchronously to both the smartphone UI
 * and the Head Unit [com.example.core.projection.CockpitPresentation].
 */
enum class ThemeMode(
    val id: String,
    val label: String
) {
    SYSTEM(id = "system", label = "Авто"),
    LIGHT(id = "light", label = "Светлая"),
    DARK(id = "dark", label = "Тёмная");

    companion object {
        fun fromId(id: String?): ThemeMode =
            entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

/**
 * Curated Volkswagen cockpit themes + automatic Day/Night switching.
 */
enum class CockpitTheme(
    val id: String,
    val label: String,
    val shortDescription: String
) {
    AUTO_DAY_NIGHT(
        id = "auto_day_night",
        label = "Авто (день/ночь)",
        shortDescription = "Автопереключение VW Daylight / VW Dark Cockpit"
    ),
    VW_DARK_COCKPIT(
        id = "vw_dark_cockpit",
        label = "VW Dark Cockpit",
        shortDescription = "Тёмно-графитовый фон и мягкие стальные акценты"
    ),
    VW_R_LINE(
        id = "vw_r_line",
        label = "VW R-Line",
        shortDescription = "Глубокий антрацит, строгая геометрия, акценты R-Line"
    ),
    VW_DAYLIGHT(
        id = "vw_daylight",
        label = "VW Daylight",
        shortDescription = "Спокойный светлый фон без жёсткого белого блика"
    ),
    VW_CLASSIC_MFA(
        id = "vw_classic_mfa",
        label = "VW Classic MFA",
        shortDescription = "Классическая приборка VW с акцентом на числа и таблицы"
    );

    companion object {
        fun fromId(id: String?): CockpitTheme =
            entries.firstOrNull { it.id == id } ?: AUTO_DAY_NIGHT
    }
}

/**
 * SharedPreferences-backed reactive store for [ThemeMode] and [CockpitTheme].
 */
object ThemePreferences {
    private const val PREFS_NAME = "carlife_bridge_prefs"
    private const val KEY_THEME_MODE = "app_theme_mode"
    private const val KEY_COCKPIT_THEME = "app_cockpit_theme"

    private val _themeMode = MutableStateFlow(ThemeMode.SYSTEM)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _cockpitTheme = MutableStateFlow(CockpitTheme.AUTO_DAY_NIGHT)
    val cockpitTheme: StateFlow<CockpitTheme> = _cockpitTheme.asStateFlow()

    fun init(context: Context): ThemeMode {
        val loadedMode = loadThemeMode(context)
        val loadedCockpit = loadCockpitTheme(context)
        _themeMode.value = loadedMode
        _cockpitTheme.value = loadedCockpit
        return loadedMode
    }

    fun loadThemeMode(context: Context): ThemeMode {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ThemeMode.fromId(prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.id))
    }

    fun loadCockpitTheme(context: Context): CockpitTheme {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return CockpitTheme.fromId(prefs.getString(KEY_COCKPIT_THEME, CockpitTheme.AUTO_DAY_NIGHT.id))
    }

    fun setThemeMode(mode: ThemeMode, context: Context? = null) {
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_THEME_MODE, mode.id).commit()
        }
        _themeMode.value = mode
        if (_cockpitTheme.value == CockpitTheme.VW_DAYLIGHT && mode == ThemeMode.DARK) {
            setCockpitTheme(CockpitTheme.VW_DARK_COCKPIT, context)
        } else if ((_cockpitTheme.value == CockpitTheme.VW_DARK_COCKPIT ||
                _cockpitTheme.value == CockpitTheme.VW_R_LINE ||
                _cockpitTheme.value == CockpitTheme.VW_CLASSIC_MFA) && mode == ThemeMode.LIGHT
        ) {
            setCockpitTheme(CockpitTheme.VW_DAYLIGHT, context)
        }
    }

    fun setCockpitTheme(theme: CockpitTheme, context: Context? = null) {
        if (context != null) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_COCKPIT_THEME, theme.id).commit()
        }
        _cockpitTheme.value = theme
    }

    fun clear(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_THEME_MODE)
            .remove(KEY_COCKPIT_THEME)
            .commit()
        _themeMode.value = ThemeMode.SYSTEM
        _cockpitTheme.value = CockpitTheme.AUTO_DAY_NIGHT
    }
}

/**
 * Extended VW MIB3 semantic colors complementing Material 3 [androidx.compose.material3.ColorScheme].
 */
@Immutable
data class VwExtendedColors(
    val isDark: Boolean,
    val cockpitTheme: CockpitTheme = CockpitTheme.VW_DARK_COCKPIT,
    val accentBlue: Color,
    val statusActiveDot: Color,
    val statusWaitingDot: Color,
    val statusWarningDot: Color,
    val statusErrorDot: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val infoContainer: Color,
    val onInfoContainer: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val errorContainerSoft: Color,
    val onErrorContainerSoft: Color,
    val textMuted: Color,
    val mutedZeroColor: Color,
    val topBarContainer: Color,
    val topBarDivider: Color,
    val ambientLightPrimary: Color,
    val ambientLightSecondary: Color,
    val mfaNumberAccent: Color
)

private val VwDarkExtendedColors = VwExtendedColors(
    isDark = true,
    cockpitTheme = CockpitTheme.VW_DARK_COCKPIT,
    accentBlue = VwDarkCockpitPrimary,
    statusActiveDot = VwStatusGreen,
    statusWaitingDot = Color(0xFF7CA7D6),
    statusWarningDot = VwStatusAmber,
    statusErrorDot = VwStatusRedDark,
    successContainer = VwNightSuccessContainer,
    onSuccessContainer = VwNightOnSuccessContainer,
    infoContainer = VwDarkCockpitPrimaryContainer,
    onInfoContainer = VwDarkCockpitOnPrimaryContainer,
    warningContainer = VwNightWarningContainer,
    onWarningContainer = VwNightOnWarningContainer,
    errorContainerSoft = VwNightErrorContainer,
    onErrorContainerSoft = VwNightOnErrorContainer,
    textMuted = VwDarkCockpitMuted,
    mutedZeroColor = VwDarkCockpitZeroMuted,
    topBarContainer = VwDarkCockpitTopBar,
    topBarDivider = VwDarkCockpitOutline,
    ambientLightPrimary = Color(0xFF7EA9D8),
    ambientLightSecondary = Color(0xFFC5D5E8),
    mfaNumberAccent = Color(0xFFD5E3F2)
)

private val VwRLineExtendedColors = VwExtendedColors(
    isDark = true,
    cockpitTheme = CockpitTheme.VW_R_LINE,
    accentBlue = VwRLinePrimary,
    statusActiveDot = VwStatusGreen,
    statusWaitingDot = VwRLinePrimary,
    statusWarningDot = VwStatusAmber,
    statusErrorDot = VwStatusRedDark,
    successContainer = VwNightSuccessContainer,
    onSuccessContainer = VwNightOnSuccessContainer,
    infoContainer = VwRLinePrimaryContainer,
    onInfoContainer = VwRLineOnPrimaryContainer,
    warningContainer = VwNightWarningContainer,
    onWarningContainer = VwNightOnWarningContainer,
    errorContainerSoft = VwNightErrorContainer,
    onErrorContainerSoft = VwNightOnErrorContainer,
    textMuted = VwRLineMuted,
    mutedZeroColor = VwRLineZeroMuted,
    topBarContainer = VwRLineTopBar,
    topBarDivider = VwRLineOutline,
    ambientLightPrimary = Color(0xFF3B82F6),
    ambientLightSecondary = Color(0xFF93B8F5),
    mfaNumberAccent = Color(0xFF9EC2FF)
)

private val VwLightExtendedColors = VwExtendedColors(
    isDark = false,
    cockpitTheme = CockpitTheme.VW_DAYLIGHT,
    accentBlue = VwDaylightPrimary,
    statusActiveDot = Color(0xFF0D9468),
    statusWaitingDot = Color(0xFF2E5E96),
    statusWarningDot = Color(0xFFD97706),
    statusErrorDot = VwStatusRedLight,
    successContainer = VwDaySuccessContainer,
    onSuccessContainer = VwDayOnSuccessContainer,
    infoContainer = VwDaylightPrimaryContainer,
    onInfoContainer = VwDaylightOnPrimaryContainer,
    warningContainer = VwDayWarningContainer,
    onWarningContainer = VwDayOnWarningContainer,
    errorContainerSoft = VwDayErrorContainer,
    onErrorContainerSoft = VwDayOnErrorContainer,
    textMuted = VwDaylightMuted,
    mutedZeroColor = VwDaylightZeroMuted,
    topBarContainer = VwDaylightTopBar,
    topBarDivider = VwDaylightOutline,
    ambientLightPrimary = Color(0xFF2B5B96),
    ambientLightSecondary = Color(0xFF6B8FB8),
    mfaNumberAccent = VwDaylightPrimary
)

private val VwClassicMfaExtendedColors = VwExtendedColors(
    isDark = true,
    cockpitTheme = CockpitTheme.VW_CLASSIC_MFA,
    accentBlue = VwClassicMfaPrimary,
    statusActiveDot = VwStatusGreen,
    statusWaitingDot = VwClassicMfaAccentWarm,
    statusWarningDot = VwClassicMfaAccentWarm,
    statusErrorDot = VwStatusRedDark,
    successContainer = VwNightSuccessContainer,
    onSuccessContainer = VwNightOnSuccessContainer,
    infoContainer = VwClassicMfaPrimaryContainer,
    onInfoContainer = VwClassicMfaOnPrimaryContainer,
    warningContainer = VwNightWarningContainer,
    onWarningContainer = VwNightOnWarningContainer,
    errorContainerSoft = VwNightErrorContainer,
    onErrorContainerSoft = VwNightOnErrorContainer,
    textMuted = VwClassicMfaMuted,
    mutedZeroColor = VwClassicMfaZeroMuted,
    topBarContainer = VwClassicMfaTopBar,
    topBarDivider = VwClassicMfaOutline,
    ambientLightPrimary = Color(0xFFC2CFDF),
    ambientLightSecondary = VwClassicMfaAccentWarm,
    mfaNumberAccent = VwClassicMfaAccentWarm
)

val LocalVwColors = staticCompositionLocalOf { VwDarkExtendedColors }

val MaterialTheme.vwColors: VwExtendedColors
    @Composable
    @ReadOnlyComposable
    get() = LocalVwColors.current

val VwDarkColorScheme = darkColorScheme(
    primary = VwNightPrimary,
    onPrimary = VwNightOnPrimary,
    primaryContainer = VwNightPrimaryContainer,
    onPrimaryContainer = VwNightOnPrimaryContainer,
    secondary = VwNightSurfaceVariant,
    onSecondary = VwNightOnBackground,
    secondaryContainer = VwNightSurfaceVariant,
    onSecondaryContainer = VwNightOnBackground,
    tertiary = VwStatusGreen,
    onTertiary = Color(0xFF022C22),
    background = VwNightBackground,
    onBackground = VwNightOnBackground,
    surface = VwNightSurface,
    onSurface = VwNightOnBackground,
    surfaceVariant = VwNightSurfaceVariant,
    onSurfaceVariant = VwNightOnSurfaceVariant,
    surfaceContainer = VwNightTopBarContainer,
    outline = VwNightOutline,
    outlineVariant = VwNightOutline,
    error = VwNightError,
    onError = Color.White,
    errorContainer = VwNightErrorContainer,
    onErrorContainer = VwNightOnErrorContainer
)

val VwLightColorScheme = lightColorScheme(
    primary = VwDayPrimary,
    onPrimary = VwDayOnPrimary,
    primaryContainer = VwDayPrimaryContainer,
    onPrimaryContainer = VwDayOnPrimaryContainer,
    secondary = VwDaySecondary,
    onSecondary = Color.White,
    secondaryContainer = VwDaySurfaceVariant,
    onSecondaryContainer = VwDayPrimary,
    tertiary = VwStatusGreen,
    onTertiary = Color.White,
    background = VwDayBackground,
    onBackground = VwDayOnBackground,
    surface = VwDaySurface,
    onSurface = VwDayOnBackground,
    surfaceVariant = VwDaySurfaceVariant,
    onSurfaceVariant = VwDayOnSurfaceVariant,
    surfaceContainer = VwDayTopBarContainer,
    outline = VwDayOutline,
    outlineVariant = VwDayOutline,
    error = VwDayError,
    onError = Color.White,
    errorContainer = VwDayErrorContainer,
    onErrorContainer = VwDayOnErrorContainer
)

val VwDarkCockpitColorScheme = darkColorScheme(
    primary = VwDarkCockpitPrimary,
    onPrimary = VwDarkCockpitOnPrimary,
    primaryContainer = VwDarkCockpitPrimaryContainer,
    onPrimaryContainer = VwDarkCockpitOnPrimaryContainer,
    secondary = VwDarkCockpitSurfaceVariant,
    onSecondary = VwDarkCockpitOnBg,
    secondaryContainer = VwDarkCockpitSurfaceVariant,
    onSecondaryContainer = VwDarkCockpitOnBg,
    tertiary = VwStatusGreen,
    onTertiary = Color(0xFF022C22),
    background = VwDarkCockpitBg,
    onBackground = VwDarkCockpitOnBg,
    surface = VwDarkCockpitSurface,
    onSurface = VwDarkCockpitOnBg,
    surfaceVariant = VwDarkCockpitSurfaceVariant,
    onSurfaceVariant = VwDarkCockpitMuted,
    surfaceContainer = VwDarkCockpitTopBar,
    outline = VwDarkCockpitOutline,
    outlineVariant = VwDarkCockpitOutline,
    error = VwNightError,
    onError = Color.White,
    errorContainer = VwNightErrorContainer,
    onErrorContainer = VwNightOnErrorContainer
)

val VwRLineColorScheme = darkColorScheme(
    primary = VwRLinePrimary,
    onPrimary = VwRLineOnPrimary,
    primaryContainer = VwRLinePrimaryContainer,
    onPrimaryContainer = VwRLineOnPrimaryContainer,
    secondary = VwRLineSurfaceVariant,
    onSecondary = VwRLineOnBg,
    secondaryContainer = VwRLineSurfaceVariant,
    onSecondaryContainer = VwRLineOnBg,
    tertiary = VwStatusGreen,
    onTertiary = Color(0xFF022C22),
    background = VwRLineBg,
    onBackground = VwRLineOnBg,
    surface = VwRLineSurface,
    onSurface = VwRLineOnBg,
    surfaceVariant = VwRLineSurfaceVariant,
    onSurfaceVariant = VwRLineMuted,
    surfaceContainer = VwRLineTopBar,
    outline = VwRLineOutline,
    outlineVariant = VwRLineOutline,
    error = VwNightError,
    onError = Color.White,
    errorContainer = VwNightErrorContainer,
    onErrorContainer = VwNightOnErrorContainer
)

val VwDaylightColorScheme = lightColorScheme(
    primary = VwDaylightPrimary,
    onPrimary = VwDaylightOnPrimary,
    primaryContainer = VwDaylightPrimaryContainer,
    onPrimaryContainer = VwDaylightOnPrimaryContainer,
    secondary = VwDaylightPrimary,
    onSecondary = VwDaylightOnPrimary,
    secondaryContainer = VwDaylightSurfaceVariant,
    onSecondaryContainer = VwDaylightPrimary,
    tertiary = VwStatusGreen,
    onTertiary = Color.White,
    background = VwDaylightBg,
    onBackground = VwDaylightOnBg,
    surface = VwDaylightSurface,
    onSurface = VwDaylightOnBg,
    surfaceVariant = VwDaylightSurfaceVariant,
    onSurfaceVariant = VwDaylightMuted,
    surfaceContainer = VwDaylightTopBar,
    outline = VwDaylightOutline,
    outlineVariant = VwDaylightOutline,
    error = VwDayError,
    onError = Color.White,
    errorContainer = VwDayErrorContainer,
    onErrorContainer = VwDayOnErrorContainer
)

val VwClassicMfaColorScheme = darkColorScheme(
    primary = VwClassicMfaPrimary,
    onPrimary = VwClassicMfaOnPrimary,
    primaryContainer = VwClassicMfaPrimaryContainer,
    onPrimaryContainer = VwClassicMfaOnPrimaryContainer,
    secondary = VwClassicMfaSurfaceVariant,
    onSecondary = VwClassicMfaOnBg,
    secondaryContainer = VwClassicMfaSurfaceVariant,
    onSecondaryContainer = VwClassicMfaOnBg,
    tertiary = VwClassicMfaAccentWarm,
    onTertiary = Color(0xFF1A1205),
    background = VwClassicMfaBg,
    onBackground = VwClassicMfaOnBg,
    surface = VwClassicMfaSurface,
    onSurface = VwClassicMfaOnBg,
    surfaceVariant = VwClassicMfaSurfaceVariant,
    onSurfaceVariant = VwClassicMfaMuted,
    surfaceContainer = VwClassicMfaTopBar,
    outline = VwClassicMfaOutline,
    outlineVariant = VwClassicMfaOutline,
    error = VwNightError,
    onError = Color.White,
    errorContainer = VwNightErrorContainer,
    onErrorContainer = VwNightOnErrorContainer
)

val VwShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp)
)

@Composable
fun resolveIsDarkTheme(themeMode: ThemeMode): Boolean = when (themeMode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

fun resolveEffectiveCockpitTheme(
    cockpitTheme: CockpitTheme,
    themeMode: ThemeMode,
    isSystemDark: Boolean
): CockpitTheme = when (cockpitTheme) {
    CockpitTheme.AUTO_DAY_NIGHT -> when (themeMode) {
        ThemeMode.LIGHT -> CockpitTheme.VW_DAYLIGHT
        ThemeMode.DARK -> CockpitTheme.VW_DARK_COCKPIT
        ThemeMode.SYSTEM -> if (isSystemDark) CockpitTheme.VW_DARK_COCKPIT else CockpitTheme.VW_DAYLIGHT
    }
    else -> cockpitTheme
}

@Composable
fun MyApplicationTheme(
    themeMode: ThemeMode? = null,
    cockpitTheme: CockpitTheme? = null,
    content: @Composable () -> Unit,
) {
    val persistedMode by ThemePreferences.themeMode.collectAsState()
    val persistedCockpit by ThemePreferences.cockpitTheme.collectAsState()
    val effectiveMode = themeMode ?: persistedMode
    val selectedCockpit = cockpitTheme ?: persistedCockpit
    val systemDark = isSystemInDarkTheme()
    val resolvedCockpit = resolveEffectiveCockpitTheme(selectedCockpit, effectiveMode, systemDark)

    val (colorScheme, extendedColors) = when (resolvedCockpit) {
        CockpitTheme.VW_DARK_COCKPIT, CockpitTheme.AUTO_DAY_NIGHT ->
            VwDarkCockpitColorScheme to VwDarkExtendedColors
        CockpitTheme.VW_R_LINE ->
            VwRLineColorScheme to VwRLineExtendedColors
        CockpitTheme.VW_DAYLIGHT ->
            VwDaylightColorScheme to VwLightExtendedColors
        CockpitTheme.VW_CLASSIC_MFA ->
            VwClassicMfaColorScheme to VwClassicMfaExtendedColors
    }

    CompositionLocalProvider(LocalVwColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = VwShapes,
            content = content
        )
    }
}

