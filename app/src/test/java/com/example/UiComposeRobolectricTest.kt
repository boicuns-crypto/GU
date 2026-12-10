package com.example

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.core.projection.AppMode
import com.example.core.projection.CarLifeUiLayoutPreferences
import com.example.core.projection.SplitScreenPairPreferences
import com.example.feature.cockpit.CockpitUiStateController
import com.example.ui.settings.ScreenAndGeometrySettingsCard
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w1280dp-h720dp-land-mdpi")
class UiComposeRobolectricTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun `cockpit left panel displays full Podklyuchenie tab and inline split-screen pairs with overlay save`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        SplitScreenPairPreferences.clear(context)
        CarLifeUiLayoutPreferences.clear(context)
        CockpitUiStateController.showGrid()

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.mainClock.advanceTimeBy(250L)

            composeRule.onNodeWithTag("left_panel_section_tabs").assertIsDisplayed()
            composeRule.onNodeWithText("Подключение").assertIsDisplayed()
            composeRule.onNodeWithTag("cockpit_split_pairs_bar").assertIsDisplayed()

            composeRule.onNodeWithTag("cockpit_save_current_pair_btn").assertIsDisplayed().performClick()
            composeRule.mainClock.advanceTimeBy(150L)
            composeRule.onNodeWithTag("save_split_pair_overlay").assertIsDisplayed()
            composeRule.onNodeWithTag("save_split_pair_confirm_btn").performClick()
            composeRule.mainClock.advanceTimeBy(150L)
            assertTrue(SplitScreenPairPreferences.pairs.value.size >= 3)
        } finally {
            CockpitUiStateController.showGrid()
            SplitScreenPairPreferences.clear(context)
            CarLifeUiLayoutPreferences.clear(context)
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
}
