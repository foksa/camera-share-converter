package dev.foksa.cameravideoconverter

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

class MainActivityTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun queueScreenOffersDocumentPicker() {
        compose.onNodeWithText("Camera Video Converter").assertIsDisplayed()
        compose.onNodeWithContentDescription("Choose videos").assertIsDisplayed()
    }
}
