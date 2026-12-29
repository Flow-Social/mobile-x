package me.floow.uikit.chat

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.floow.uikit.chat.common.ChatScreenBody
import me.floow.uikit.chat.components.VideoRecordingOverlay
import me.floow.uikit.chat.input.ChatInputController
import me.floow.uikit.chat.input.rememberChatInputController
import me.floow.uikit.chat.model.VideoRecordingMode
import me.floow.uikit.chat.model.VideoRecordingState
import me.floow.uikit.chat.model.VoiceRecordingInputState
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatComposerRecordingTest {
    @get:Rule val scenario = ActivityScenarioRule(ComponentActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    // API 36 removed the hidden InputManager API used by the project's Espresso 3.6.1.
    private val automation get() = instrumentation.uiAutomation

    @Test
    fun lightComposerFadeSurvivesHeldAndLockedVoiceAndVideoPreview() {
        val fixture = renderChat()
        val light = Color(0xFFF6F6F6)
        assertComposerFade(light)

        update {
            fixture.voice = VoiceRecordingInputState(isRecording = true)
            fixture.input.enterRecording()
        }
        assertComposerFade(light)
        update { fixture.voice = fixture.voice.copy(isLocked = true) }
        assertComposerFade(light)
        assertLockedSendArrow()
        tap(bounds(tag = "chat_input_record_button"))
        assertEquals(1, fixture.voiceSends)
        tap(bounds(description = "Удалить запись"))
        assertComposerFade(light)

        // Also exercise the first active frame before the input controller catches up.
        update { fixture.video = VideoRecordingState(mode = VideoRecordingMode.Recording) }
        assertComposerFade(light)
        assertEquals(Color.Blue, centerPixel(bounds(tag = "fake_camera")))
        update {
            fixture.video = fixture.video.copy(isLocked = true)
            fixture.input.enterRecording()
        }
        assertComposerFade(light)
        assertLockedSendArrow()
        tap(bounds(tag = "chat_input_record_button"))
        update {
            assertEquals(1, fixture.videoSends)
            fixture.video = fixture.video.copy(mode = VideoRecordingMode.Preview)
        }
        assertComposerFade(light)
        val preview = bounds(tag = "fake_video_preview")
        assertEquals(Color.Cyan, centerPixel(preview))
        tap(preview)
        assertEquals(1, fixture.previewToggles)
        tap(bounds(description = "Удалить запись"))
        assertComposerFade(light)
        assertEquals(2, fixture.cancels)
    }

    @Test
    fun darkComposerKeepsDarkFillWhileRecordingOverAnImeInset() {
        val fixture = renderChat(dark = true)
        val dark = Color(0xFF121217)
        assertComposerFade(dark)

        update {
            // Supply insets without requesting a real keyboard.
            fixture.imeHeight = 240
            fixture.input.onTextFieldFocusChanged(true)
            fixture.input.onImeHeightChanged(fixture.imeHeight)
        }
        val spacer = bounds(tag = "chat_bottom_spacer")
        update {
            fixture.voice = VoiceRecordingInputState(isRecording = true)
            fixture.input.enterRecording()
        }
        val during = bounds(tag = "chat_bottom_spacer")
        assertEquals(spacer.height(), during.height())
        assertEquals(dark, centerPixel(during))
        update {
            fixture.voice = VoiceRecordingInputState()
            fixture.input.exitRecordingWithRestore()
            fixture.imeHeight = 0
            fixture.input.onImeHeightChanged(0)
        }
        assertComposerFade(dark)
    }

    private fun assertComposerFade(expected: Color) {
        val row = bounds(tag = "chat_input_row")
        val x = row.left + row.width() / 64 // Outside the capsule and recording buttons.
        val image = screenshot()
        try {
            fun distance(y: Int): Float {
                val pixel = Color(image.getPixel(x, y))
                return maxOf(abs(pixel.red - expected.red), abs(pixel.green - expected.green), abs(pixel.blue - expected.blue))
            }
            val top = distance(row.top + 1)
            val bottom = distance(row.bottom - 2)
            assertTrue("Backdrop must still show through above the composer: $top", top > 0.15f)
            assertTrue("Fade must approach the themed chat color at the bottom: $bottom/$top", bottom < top * 0.55f)
        } finally {
            image.recycle()
        }
    }

    private fun assertLockedSendArrow() {
        val button = bounds(description = "send recording")
        // The up-arrow has a white vertical stem here. The old paper plane does not.
        val stem = pixel(button.centerX(), button.top + button.height() * 3 / 4)
        assertTrue("Locked send must render the white arrow stem", minOf(stem.red, stem.green, stem.blue) > 0.90f)
    }

    private fun centerPixel(rect: Rect) = pixel(rect.centerX(), rect.centerY())

    private fun pixel(x: Int, y: Int): Color {
        val image = screenshot()
        return try { Color(image.getPixel(x, y)) } finally { image.recycle() }
    }

    private fun screenshot(): Bitmap {
        val image = checkNotNull(automation.takeScreenshot())
        if (image.config != Bitmap.Config.HARDWARE) return image
        return checkNotNull(image.copy(Bitmap.Config.ARGB_8888, false)).also { image.recycle() }
    }

    private fun bounds(tag: String? = null, description: String? = null): Rect {
        fun find(node: AccessibilityNodeInfo): Rect? {
            val matches = if (tag != null) tag == node.viewIdResourceName else description == node.contentDescription?.toString()
            if (matches && node.refresh() && node.isVisibleToUser) return Rect().also(node::getBoundsInScreen)
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { find(it)?.let { result -> return result } }
            }
            return null
        }
        repeat(20) {
            automation.rootInActiveWindow?.let { find(it)?.let { result -> return result } }
            SystemClock.sleep(50L)
        }
        error("Composer element not found: ${tag ?: description}")
    }

    private fun tap(rect: Rect) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, rect.exactCenterX(), rect.exactCenterY(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue(automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        settle()
    }

    private fun update(action: () -> Unit) {
        scenario.scenario.onActivity { action() }
        settle()
    }

    private fun settle() {
        // Allow the short recording-control tweens to finish on the real frame clock.
        SystemClock.sleep(400L)
        instrumentation.waitForIdleSync()
    }

    private fun renderChat(dark: Boolean = false): Fixture = Fixture().also { fixture ->
        val service = automation.serviceInfo
        service.flags = service.flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        automation.serviceInfo = service
        scenario.scenario.onActivity { activity -> activity.setContent { ChatFixture(fixture, dark) } }
        settle()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun ChatFixture(fixture: Fixture, dark: Boolean) {
        MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
            val input = rememberChatInputController("", null, 240) {}
            fixture.input = input
            ChatScreenBody(
                title = null,
                subtitle = null,
                isSavedMessages = false,
                onBackClick = {},
                isSelectionMode = false,
                selectedCount = 0,
                canCopySelection = false,
                canDeleteSelection = false,
                onSelectionCloseClick = {},
                onCopySelectionClick = {},
                onDeleteSelectionClick = {},
                selectedCountLabel = "",
                closeContentDescription = "",
                copyContentDescription = "",
                deleteContentDescription = "",
                showInputBar = true,
                inputController = input,
                actualImeHeightPx = fixture.imeHeight,
                onSendClick = {},
                sendButtonActive = false,
                isEditMode = false,
                showEmojiButton = false,
                showRecordButton = true,
                voiceRecordingState = { fixture.voice },
                recordingState = fixture.video,
                onVoiceDraftSend = { fixture.voiceSends++ },
                onRecordSendClick = { fixture.videoSends++ },
                onRecordSwipeLeft = {
                    fixture.cancels++
                    fixture.voice = VoiceRecordingInputState()
                    fixture.video = VideoRecordingState()
                    fixture.input.exitRecordingWithRestore()
                },
                modifier = Modifier.semantics { testTagsAsResourceId = true },
                content = { modifier, _, _ ->
                    Box(modifier.background(Color(0xFF00E777)))
                },
                screenOverlay = { modifier ->
                    if (dark && fixture.imeHeight > 0) Box(modifier.background(Color.Magenta))
                    VideoRecordingOverlay(
                        state = fixture.video,
                        modifier = modifier,
                        onTogglePreviewPlayback = { fixture.previewToggles++ },
                        cameraPreview = { Box(Modifier.fillMaxSize().background(Color.Blue).testTag("fake_camera")) },
                        videoPreview = { Box(Modifier.fillMaxSize().background(Color.Cyan).testTag("fake_video_preview")) },
                    )
                },
            )
        }
    }

    private class Fixture {
        lateinit var input: ChatInputController
        var imeHeight by mutableIntStateOf(0)
        var voice by mutableStateOf(VoiceRecordingInputState())
        var video by mutableStateOf(VideoRecordingState())
        var voiceSends = 0
        var videoSends = 0
        var previewToggles = 0
        var cancels = 0
    }
}
