package com.example

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.core.projection.AppMode
import com.example.core.projection.CarLifeUiLayoutPreferences
import com.example.core.projection.SplitScreenPairPreferences
import com.example.feature.cockpit.CockpitUiStateController
import com.example.feature.cockpit.LauncherFilterPreferences
import com.example.ui.settings.ScreenAndGeometrySettingsCard
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w1280dp-h720dp-land-mdpi")
class UiComposeRobolectricTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun `cockpit left panel shows gear settings without Podklyuchenie, renders VW widgets, and creates split scenario`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        SplitScreenPairPreferences.clear(context)
        CarLifeUiLayoutPreferences.clear(context)
        LauncherFilterPreferences.resetAutoPackages(context)
        CarLifeUiLayoutPreferences.setSamsungSplitSecondApp(context, "ru.yandex.music", "Яндекс Музыка")
        CockpitUiStateController.showGrid()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.mainClock.advanceTimeBy(250L)

            composeRule.onNodeWithTag("left_panel_section_tabs").assertIsDisplayed()
            composeRule.onNodeWithTag("nav_app_launcher").assertIsDisplayed()
            composeRule.onNodeWithTag("nav_settings").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Настройки").assertIsDisplayed()
            composeRule.onNodeWithText("Подключение").assertDoesNotExist()
            composeRule.onNodeWithTag("cockpit_split_pairs_bar").assertDoesNotExist()
            composeRule.onNodeWithTag("cockpit_map_provider_selector").assertDoesNotExist()
            composeRule.onNodeWithTag("launch_cockpit_replacement_banner").assertDoesNotExist()

            composeRule.onNodeWithTag("vw_cockpit_widgets_row").assertIsDisplayed()
            composeRule.onNodeWithTag("cockpit_scenarios_menu_row").assertIsDisplayed()
            composeRule.onNodeWithTag("cockpit_scenarios_bar").assertIsDisplayed()
            composeRule.onNodeWithTag("scenario_chip_preset_2gis_media").assertIsDisplayed()
            composeRule.onNodeWithTag("add_scenario_button").assertIsDisplayed().performClick()

            composeRule.mainClock.advanceTimeBy(150L)
            composeRule.onNodeWithTag("create_split_scenario_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("scenario_save_confirm_btn").performClick()
            composeRule.mainClock.advanceTimeBy(150L)

            assertTrue(SplitScreenPairPreferences.pairs.value.any { !it.isPreset })
        } finally {
            CockpitUiStateController.showGrid()
            SplitScreenPairPreferences.clear(context)
            CarLifeUiLayoutPreferences.clear(context)
            LauncherFilterPreferences.resetAutoPackages(context)
            controller.pause().destroy()
        }
    }

    @Test
    fun `nav_settings shows 4 grouped sections, VW themes, and hosts Podklyuchenie screen inside Settings`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        SplitScreenPairPreferences.clear(context)
        CarLifeUiLayoutPreferences.clear(context)
        CockpitUiStateController.showGrid()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.mainClock.advanceTimeBy(200L)
            composeRule.onNodeWithTag("nav_settings").performClick()
            composeRule.mainClock.advanceTimeBy(200L)
            composeRule.onNodeWithTag("settings_list").assertIsDisplayed()
            composeRule.onNodeWithTag("settings_group_carlife_cockpit").assertIsDisplayed()
            composeRule.onNodeWithTag("app_mode_switcher_card").assertIsDisplayed()
            composeRule.onNodeWithTag("mediaprojection_diagnostic_panel").assertDoesNotExist()
            composeRule.onNodeWithTag("settings_map_provider_selector").assertDoesNotExist()
            composeRule.onNodeWithTag("cockpit_replacement_settings_card").assertDoesNotExist()
            composeRule.onNodeWithTag("samsung_split_screen_switch").assertDoesNotExist()
            composeRule.onNodeWithTag("auto_launch_replacement_switch").assertDoesNotExist()

            // Podklyuchenie lives inside Settings and returns cleanly back to Settings
            composeRule.onNodeWithTag("settings_open_connection_tab_btn").performClick()
            composeRule.mainClock.advanceTimeBy(200L)
            composeRule.onNodeWithTag("connection_back_to_settings_btn").assertIsDisplayed().performClick()
            composeRule.mainClock.advanceTimeBy(200L)
            composeRule.onNodeWithTag("settings_list").assertIsDisplayed()

            // Scroll through all grouped settings sections & VW theme selector
            composeRule.onNodeWithTag("settings_list").performScrollToIndex(2)
            composeRule.mainClock.advanceTimeBy(100L)
            composeRule.onNodeWithTag("cockpit_theme_selector").assertExists()

            composeRule.onNodeWithTag("settings_list").performScrollToIndex(3)
            composeRule.mainClock.advanceTimeBy(100L)
            composeRule.onNodeWithTag("settings_group_screen_geometry").assertIsDisplayed()

            composeRule.onNodeWithTag("settings_list").performScrollToIndex(6)
            composeRule.mainClock.advanceTimeBy(100L)
            composeRule.onNodeWithTag("settings_group_mirroring_media").assertIsDisplayed()

            composeRule.onNodeWithTag("settings_list").performScrollToIndex(11)
            composeRule.mainClock.advanceTimeBy(100L)
            composeRule.onNodeWithTag("settings_group_navigation_buttons").assertIsDisplayed()
        } finally {
            CockpitUiStateController.showGrid()
            SplitScreenPairPreferences.clear(context)
            CarLifeUiLayoutPreferences.clear(context)
            controller.pause().destroy()
        }
    }

    @Test
    fun `Auto tab allows adding and removing installed apps via picker dialog`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        SplitScreenPairPreferences.clear(context)
        CarLifeUiLayoutPreferences.clear(context)
        LauncherFilterPreferences.saveSelectedFilter(
            context,
            LauncherFilterPreferences.FILTER_AUTO
        )
        LauncherFilterPreferences.resetAutoPackages(context)
        CockpitUiStateController.showGrid()

        val samplePkg = "org.telegram.messenger"
        val shadowPm = Shadows.shadowOf(context.packageManager)
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(
            android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            },
            android.content.pm.ResolveInfo().apply {
                activityInfo = android.content.pm.ActivityInfo().apply {
                    packageName = samplePkg
                    name = "$samplePkg.MainActivity"
                    exported = true
                }
                nonLocalizedLabel = "Telegram"
            }
        )
        kotlinx.coroutines.runBlocking {
            com.example.feature.cockpit.CarLifeLauncherRepository.loadInstalledApps(context)
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        composeRule.mainClock.autoAdvance = false
        try {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            composeRule.mainClock.advanceTimeBy(400L)

            composeRule.onNodeWithTag("filter_auto_apps_chip").assertIsDisplayed()
            composeRule.onNodeWithTag("app_tile_$samplePkg").assertDoesNotExist()
            composeRule.onNodeWithTag("add_auto_app_tile").assertIsDisplayed()
            composeRule.onNodeWithTag("manage_auto_apps_button").assertIsDisplayed().performClick()
            composeRule.mainClock.advanceTimeBy(150L)

            composeRule.onNodeWithTag("auto_apps_picker_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("auto_apps_search_input").assertIsDisplayed()

            composeRule.onNodeWithTag("auto_app_toggle_$samplePkg").performClick()
            composeRule.mainClock.advanceTimeBy(120L)
            assertTrue(LauncherFilterPreferences.initAutoApps(context).customPackages.contains(samplePkg))

            composeRule.onNodeWithTag("auto_apps_done_btn").performClick()
            composeRule.mainClock.advanceTimeBy(150L)
            composeRule.onNodeWithTag("auto_apps_picker_dialog").assertDoesNotExist()
            composeRule.onNodeWithTag("app_tile_$samplePkg").assertIsDisplayed()

            // Remove back via header add/manage button
            composeRule.onNodeWithTag("manage_auto_apps_button").performClick()
            composeRule.mainClock.advanceTimeBy(120L)
            composeRule.onNodeWithTag("auto_app_toggle_$samplePkg").performClick()
            composeRule.mainClock.advanceTimeBy(120L)
            assertFalse(LauncherFilterPreferences.initAutoApps(context).customPackages.contains(samplePkg))
            composeRule.onNodeWithTag("auto_apps_done_btn").performClick()
            composeRule.mainClock.advanceTimeBy(120L)
            composeRule.onNodeWithTag("app_tile_$samplePkg").assertDoesNotExist()
        } finally {
            CockpitUiStateController.showGrid()
            SplitScreenPairPreferences.clear(context)
            CarLifeUiLayoutPreferences.clear(context)
            LauncherFilterPreferences.resetAutoPackages(context)
            controller.pause().destroy()
        }
    }

    @Test
    fun `screen geometry settings card triggers 1280x768 and 1024x720 presets cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CarLifeUiLayoutPreferences.clear(context)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        composeRule.mainClock.autoAdvance = false
        try {
            var selectedWidth = 1280
            var selectedHeight = 720
            var serviceNotifiedCount = 0

            controller.get().setContent {
                MyApplicationTheme(themeMode = ThemeMode.DARK) {
                    var widthState by remember { mutableIntStateOf(1280) }
                    var heightState by remember { mutableIntStateOf(720) }
                    var isAuto by remember { mutableStateOf(false) }
                    var applyOnCable by remember { mutableStateOf(false) }

                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        ScreenAndGeometrySettingsCard(
                            activeAppMode = AppMode.COCKPIT,
                            isAutoHuResolution = isAuto,
                            configuredWidth = widthState,
                            configuredHeight = heightState,
                            applyResolutionOnCableConnect = applyOnCable,
                            isStreamingActive = false,
                            onSelectAutoResolution = { isAuto = true },
                            onSelectResolution = { w, h ->
                                isAuto = false
                                widthState = w
                                heightState = h
                                selectedWidth = w
                                selectedHeight = h
                            },
                            onToggleApplyResolutionOnCableConnect = { applyOnCable = it },
                            onNotifyServiceConfigChanged = { serviceNotifiedCount++ }
                        )
                    }
                }
            }
            composeRule.mainClock.advanceTimeBy(150L)

            composeRule.onNodeWithTag("res_1280x768_btn").performScrollTo().assertIsDisplayed().performClick()
            composeRule.mainClock.advanceTimeBy(100L)
            assertEquals(1280, selectedWidth)
            assertEquals(768, selectedHeight)

            composeRule.onNodeWithTag("res_1024x720_btn").performScrollTo().assertIsDisplayed().performClick()
            composeRule.mainClock.advanceTimeBy(100L)
            assertEquals(1024, selectedWidth)
            assertEquals(720, selectedHeight)
        } finally {
            CarLifeUiLayoutPreferences.clear(context)
            controller.pause().destroy()
        }
    }

    @Test
    fun `floatingCockpitSettingsCard toggles preferences, grants overlay prompt, and resets position`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CarLifeUiLayoutPreferences.clear(context)
        CarLifeUiLayoutPreferences.setFloatingCockpitPosition(context, 0.77f, 0.55f)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        composeRule.mainClock.autoAdvance = false
        try {
            var overlaySettingsClicks = 0
            var serviceNotifiedCount = 0

            controller.get().setContent {
                MyApplicationTheme(themeMode = ThemeMode.DARK) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        com.example.ui.settings.FloatingCockpitSettingsCard(
                            hasOverlayPermission = false,
                            onOpenOverlaySettings = { overlaySettingsClicks++ },
                            onNotifyServiceConfigChanged = { serviceNotifiedCount++ }
                        )
                    }
                }
            }
            composeRule.mainClock.advanceTimeBy(150L)

            composeRule.onNodeWithTag("floating_cockpit_settings_card").assertIsDisplayed()
            composeRule.onNodeWithTag("floating_cockpit_grant_overlay_btn").performScrollTo().assertIsDisplayed().performClick()
            assertEquals(1, overlaySettingsClicks)

            assertTrue(CarLifeUiLayoutPreferences.config.value.floatingCockpitOnlyWhenUsbConnected)
            composeRule.onNodeWithTag("floating_cockpit_only_usb_switch").performScrollTo().performClick()
            composeRule.mainClock.advanceTimeBy(100L)
            assertFalse(CarLifeUiLayoutPreferences.config.value.floatingCockpitOnlyWhenUsbConnected)
            composeRule.onNodeWithTag("floating_cockpit_only_usb_switch").performScrollTo().performClick()
            composeRule.mainClock.advanceTimeBy(100L)
            assertTrue(CarLifeUiLayoutPreferences.config.value.floatingCockpitOnlyWhenUsbConnected)

            composeRule.onNodeWithTag("floating_cockpit_reset_pos_btn").performScrollTo().performClick()
            composeRule.mainClock.advanceTimeBy(100L)
            assertEquals(0.03f, CarLifeUiLayoutPreferences.config.value.floatingCockpitPosXFraction, 0.001f)
            assertEquals(0.18f, CarLifeUiLayoutPreferences.config.value.floatingCockpitPosYFraction, 0.001f)

            composeRule.onNodeWithTag("floating_cockpit_button_switch").performScrollTo().performClick()
            composeRule.mainClock.advanceTimeBy(100L)
            assertFalse(CarLifeUiLayoutPreferences.config.value.floatingCockpitButtonEnabled)
            assertTrue(serviceNotifiedCount >= 4)
        } finally {
            CarLifeUiLayoutPreferences.clear(context)
            controller.pause().destroy()
        }
    }

    @Test
    fun `floatingCockpitPill renders compact icon without label and triggers click callback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        composeRule.mainClock.autoAdvance = false
        try {
            var clicks = 0
            controller.get().setContent {
                MyApplicationTheme(themeMode = ThemeMode.DARK) {
                    com.example.core.projection.FloatingCockpitPill(
                        isUsbConnected = true,
                        onClick = { clicks++ }
                    )
                }
            }
            composeRule.mainClock.advanceTimeBy(150L)

            val buttonNode = composeRule.onNodeWithTag("floating_cockpit_return_button")
                .assertIsDisplayed()
            val bounds = buttonNode.fetchSemanticsNode().boundsInRoot
            val expectedPx = 48f * context.resources.displayMetrics.density
            assertEquals(expectedPx, bounds.width, 2f)
            assertEquals(expectedPx, bounds.height, 2f)

            composeRule.onNodeWithContentDescription("Вернуться в Кокпит", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithText("Кокпит").assertDoesNotExist()
            buttonNode.performClick()
            assertEquals(1, clicks)
        } finally {
            CarLifeUiLayoutPreferences.clear(context)
            controller.pause().destroy()
        }
    }

    @Test
    fun `MainActivity ACTION_RETURN_TO_COCKPIT returns from Settings tab back to Cockpit grid`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        SplitScreenPairPreferences.clear(context)
        CarLifeUiLayoutPreferences.clear(context)
        com.example.core.projection.FloatingCockpitOverlayState.resetForTest()
        CockpitUiStateController.showGrid()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.mainClock.advanceTimeBy(200L)

            // Switch to Settings tab and verify Settings list is displayed
            composeRule.onNodeWithTag("nav_settings").performClick()
            composeRule.mainClock.advanceTimeBy(200L)
            composeRule.onNodeWithTag("settings_list").assertIsDisplayed()

            // Deliver ACTION_RETURN_TO_COCKPIT via onNewIntent (as triggered by tapping FloatingCockpitOverlay)
            controller.newIntent(
                android.content.Intent(context, MainActivity::class.java).apply {
                    action = MainActivity.ACTION_RETURN_TO_COCKPIT
                }
            )
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            composeRule.mainClock.advanceTimeBy(250L)

            composeRule.onNodeWithTag("settings_list").assertDoesNotExist()
            composeRule.onNodeWithTag("cockpit_scenarios_bar").assertIsDisplayed()
        } finally {
            CockpitUiStateController.showGrid()
            SplitScreenPairPreferences.clear(context)
            CarLifeUiLayoutPreferences.clear(context)
            com.example.core.projection.FloatingCockpitOverlayState.resetForTest()
            controller.pause().destroy()
        }
    }
}
