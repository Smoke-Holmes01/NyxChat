package io.nyxchat.android

import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule

// Perform the physical tap first. The system IME animation runs outside Compose's test clock.
// Wait for the focused editor to settle before typing or tapping an adjacent action.
internal fun AndroidComposeTestRule<*, MainActivity>.typeInComposer(value: String) {
    val field = onNode(hasSetTextAction())
    field.assertIsDisplayed().performClick()
    waitForStablePosition(hasSetTextAction() and isFocused())
    field.assertIsFocused().performTextInput(value)
    waitForIdle()
}

internal fun AndroidComposeTestRule<*, MainActivity>.waitForStablePosition(matcher: SemanticsMatcher) {
    var lastTop = Float.NaN
    var stableSince = SystemClock.uptimeMillis()
    waitUntil(8000) {
        val node = onAllNodes(matcher).fetchSemanticsNodes().singleOrNull()
        val top = node?.boundsInRoot?.top
        if (top == null || top != lastTop) {
            lastTop = top ?: Float.NaN
            stableSince = SystemClock.uptimeMillis()
        }
        top != null && SystemClock.uptimeMillis() - stableSince >= 350
    }
}
