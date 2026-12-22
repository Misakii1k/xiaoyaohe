package com.medbox.app.nativeapp.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medbox.app.nativeapp.NativeDesignPreviewActivity
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MedboxDesignSystemUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<NativeDesignPreviewActivity>()

    @Test
    fun previewActivityRendersAllCoreComponentsWith48dpTargetsAndEdgeToEdgeInsets() {
        composeRule.onNodeWithTag("preview_root").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_filled").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_tonal").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_outlined").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_danger").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_text").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("slot_chip_morning").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("stepper_minus").performScrollTo().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithTag("stepper_plus").performScrollTo().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)

        // Verify edge-to-edge top header respects status bar insets on Android 15/16 devices
        composeRule.onNodeWithTag("preview_header").performScrollTo()
        val rootBounds = composeRule.onNodeWithTag("preview_root").fetchSemanticsNode().boundsInRoot
        val headerBounds = composeRule.onNodeWithTag("preview_header").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Edge-to-edge header top (${headerBounds.top}) must be below status bar inset relative to root (${rootBounds.top})",
            headerBounds.top > rootBounds.top
        )
    }

    @Test
    fun interactiveComponentsExposeTalkBackSemanticsAndUpdateState() {
        composeRule.onNodeWithContentDescription("增加每日片数").performScrollTo().performClick()
        composeRule.onNodeWithTag("stepper_value").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("segment_item_1")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.onNodeWithTag("segment_item_1")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))

        // Switch theme toggles in preview activity to verify dark, dynamic & care mode runtime switching
        composeRule.onNodeWithTag("toggle_dark_mode").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("toggle_dynamic_color").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("toggle_care_mode").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag("btn_filled").performScrollTo().assertHeightIsAtLeast(52.dp)
    }

    @Test
    fun confirmDialogAndFeedbackStatesRenderAndRespond() {
        composeRule.onNodeWithTag("btn_danger").performScrollTo().performClick()
        composeRule.onNodeWithText("确认删除此记录？").assertIsDisplayed()
        composeRule.onNodeWithTag("dialog_cancel_btn").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithText("确认删除此记录？").assertDoesNotExist()

        composeRule.onNodeWithTag("btn_text").performScrollTo()
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("btn_text").performClick()
            composeRule.mainClock.advanceTimeBy(300L)
            composeRule.onNodeWithText("撤销").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
            composeRule.mainClock.advanceTimeBy(300L)
            composeRule.onNodeWithText("撤销").assertDoesNotExist()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }
}
