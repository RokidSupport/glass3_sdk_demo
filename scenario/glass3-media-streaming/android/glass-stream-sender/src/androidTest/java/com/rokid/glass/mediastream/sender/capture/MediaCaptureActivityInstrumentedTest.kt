package com.rokid.glass.mediastream.sender.capture

import android.Manifest
import android.app.Activity
import android.graphics.Rect
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.rokid.glass.mediastream.sender.R
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * 只在真实 Glass3 上执行的原始媒体端到端检查。
 *
 * 普通 Android 手机没有 Rokid 媒体服务，因此会跳过本用例。测试仅删除本轮新生成的应用专属
 * JPEG/WAV，不清空客户已有文件。运行时请确保相机和麦克风没有被其他应用占用。
 */
@RunWith(AndroidJUnit4::class)
class MediaCaptureActivityInstrumentedTest {
    private val permissionRule = GrantPermissionRule.grant(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO,
    )
    private val activityRule = ActivityScenarioRule(MediaCaptureActivity::class.java)

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(permissionRule).around(activityRule)

    private val filesBefore = linkedSetOf<String>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before
    fun requireGlassAndRememberExistingFiles() {
        assumeTrue(
            "This device test requires Glass3 hardware",
            Build.MODEL.contains("glass", ignoreCase = true) ||
                Build.PRODUCT.contains("glass", ignoreCase = true),
        )
        filesBefore += currentMediaFiles()
    }

    @After
    fun removeOnlyFilesCreatedByThisRun() {
        (currentMediaFiles() - filesBefore).forEach { File(it).delete() }
    }

    @Test
    fun capture_snapshot_record_play_and_release_complete_on_glass() {
        val scenario = activityRule.scenario

        scenario.onActivity { activity ->
            assertEquals(R.id.videoEnabled, activity.currentFocus?.id)
            activity.assertFocusCycle()
            val video = activity.findViewById<CheckBox>(R.id.videoEnabled)
            val audio = activity.findViewById<CheckBox>(R.id.audioEnabled)
            activity.swipeAndAssertFocus(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.audioEnabled)
            assertTrue(video.isChecked)
            assertTrue(audio.isChecked)
            assertEquals(activity.getString(R.string.capture_toggle_hint), activity.textOf(R.id.actionHint))

            activity.pressKey(KeyEvent.KEYCODE_ENTER)
            assertFalse(audio.isChecked)
            assertEquals(R.id.audioEnabled, activity.currentFocus?.id)
            activity.swipeAndAssertFocus(KeyEvent.KEYCODE_DPAD_LEFT, R.id.videoEnabled)
            activity.swipeAndAssertFocus(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.audioEnabled)
            assertTrue(video.isChecked)
            assertFalse(audio.isChecked)
            activity.pressKey(KeyEvent.KEYCODE_ENTER)
            assertTrue(audio.isChecked)
            assertEquals(R.id.audioEnabled, activity.currentFocus?.id)

            activity.swipeAndAssertFocus(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.startButton)
            activity.swipeAndAssertFocus(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.stopButton)
            activity.assertUnavailable(R.id.stopButton, R.string.capture_hint_stop)
            activity.swipeAndAssertFocus(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.saveFrameButton)
            activity.assertUnavailable(R.id.saveFrameButton, R.string.capture_hint_snapshot)
            activity.swipeAndAssertFocus(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.startRecordingButton)
            assertTrue(activity.findViewById<View>(R.id.startRecordingButton).isClickable)
            assertEquals(activity.getString(R.string.capture_hint_record_direct), activity.textOf(R.id.actionHint))
            assertEquals(video.currentTextColor, activity.findViewById<TextView>(R.id.startRecordingButton).currentTextColor)

            activity.focusAndClick(R.id.startButton)
        }
        awaitActivity(scenario) { activity ->
            activity.textOf(R.id.videoMetrics).contains("1280 × 720") &&
                activity.textOf(R.id.audioMetrics).contains("16000 Hz") &&
                !activity.textOf(R.id.audioMetrics).contains("音量：--") &&
                activity.findViewById<View>(R.id.saveFrameButton).isClickable &&
                activity.findViewById<View>(R.id.startRecordingButton).isClickable
        }

        scenario.onActivity { activity ->
            assertEquals(R.id.stopButton, activity.currentFocus?.id)
            activity.assertFocusCycle()
            activity.focusAndClick(R.id.saveFrameButton)
        }
        awaitActivity(scenario) { it.textOf(R.id.snapshotStatus).contains("已保存") }
        scenario.onActivity { activity ->
            val path = activity.textOf(R.id.jpegPath).removePrefix("JPEG：")
            assertTrue(File(path).isFile)
            assertTrue(File(path).length() > 0L)
            assertTrue(activity.textOf(R.id.savedLocations).contains("Pictures"))
            assertTrue(activity.findViewById<View>(R.id.savedPathsButton).getGlobalVisibleRect(Rect()))
            activity.focusAndClick(R.id.savedPathsButton)
        }
        awaitActivity(scenario) { it.findViewById<View>(R.id.jpegPath).isShown }
        scenario.onActivity { activity ->
            assertEquals(R.id.returnToCaptureButton, activity.currentFocus?.id)
            assertTrue(activity.textOf(R.id.jpegPath).endsWith(".jpg"))
            activity.pressKey(KeyEvent.KEYCODE_ENTER)
            assertEquals(R.id.savedPathsButton, activity.currentFocus?.id)
            activity.focusAndClick(R.id.captureDetailsButton)
        }
        awaitActivity(scenario) { it.findViewById<View>(R.id.videoMetrics).isShown }
        scenario.onActivity { activity ->
            assertFalse(activity.findViewById<View>(R.id.jpegPath).isShown)
            val scroll = activity.findViewById<ScrollView>(R.id.informationScroll)
            scroll.getChildAt(0).minimumHeight = scroll.height * 2
        }
        awaitActivity(scenario) { it.findViewById<ScrollView>(R.id.informationScroll).canScrollVertically(1) }
        scenario.onActivity { activity ->
            val scroll = activity.findViewById<ScrollView>(R.id.informationScroll)
            activity.pressKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            val pageOffset = scroll.scrollY
            assertTrue(pageOffset > 0)
            activity.pressKey(KeyEvent.KEYCODE_DPAD_DOWN)
            assertEquals(pageOffset, scroll.scrollY)
            activity.pressKey(KeyEvent.KEYCODE_DPAD_LEFT)
            assertEquals(0, scroll.scrollY)
            activity.onBackPressedDispatcher.onBackPressed()
            assertEquals(R.id.captureDetailsButton, activity.currentFocus?.id)
            scroll.getChildAt(0).minimumHeight = 0
            activity.focusAndClick(R.id.startRecordingButton)
        }
        awaitActivity(scenario) { it.textOf(R.id.recordingStatus).contains("录音中") }
        Thread.sleep(RECORDING_DURATION_MS)
        scenario.onActivity { activity ->
            assertEquals(R.id.stopRecordingButton, activity.currentFocus?.id)
            activity.assertFocusCycle()
            activity.focusAndClick(R.id.stopRecordingButton)
        }
        awaitActivity(scenario) { it.textOf(R.id.recordingStatus).contains("已保存") }
        scenario.onActivity { activity ->
            val path = activity.textOf(R.id.wavPath).removePrefix("WAV：")
            assertTrue(File(path).isFile)
            assertTrue(File(path).length() > WAV_HEADER_BYTES)
            assertTrue(activity.textOf(R.id.savedLocations).contains("Pictures"))
            assertTrue(activity.textOf(R.id.savedLocations).contains("Music"))
            activity.focusAndClick(R.id.savedPathsButton)
        }
        awaitActivity(scenario) { it.findViewById<View>(R.id.wavPath).isShown }
        scenario.onActivity { activity ->
            assertTrue(activity.textOf(R.id.wavPath).endsWith(".wav"))
            assertTrue(activity.textOf(R.id.jpegPath).endsWith(".jpg"))
            activity.pressKey(KeyEvent.KEYCODE_ENTER)
            activity.focusAndClick(R.id.stopButton)
        }
        awaitActivity(scenario) { it.textOf(R.id.statusTitle) == "准备原始媒体采集" }

        scenario.onActivity { it.assertFocusCycle() }
        val playback = launchPlayback(scenario)
        awaitPlayback(playback) { activity ->
            val progress = activity.findViewById<ProgressBar>(R.id.playbackProgress)
            activity.textOf(R.id.playbackTitle) == activity.getString(R.string.playback_playing) &&
                progress.isShown && progress.progress in 1 until progress.max
        }
        instrumentation.runOnMainSync {
            assertEquals(R.id.stopPlaybackButton, playback.currentFocus?.id)
            playback.pressKey(KeyEvent.KEYCODE_DPAD_DOWN)
            assertFalse(playback.isFinishing)
            playback.pressKey(KeyEvent.KEYCODE_ENTER)
        }
        awaitActivity(scenario) { it.textOf(R.id.playbackStatus).contains("可以播放") }

        scenario.close()
    }

    @Test
    fun recording_from_idle_starts_only_audio_and_releases_it_when_stopped() {
        val scenario = activityRule.scenario
        scenario.onActivity { activity ->
            assertEquals("准备原始媒体采集", activity.textOf(R.id.statusTitle))
            // Keep both capture selections checked. Direct recording should never open the camera.
            assertTrue(activity.findViewById<CheckBox>(R.id.videoEnabled).isChecked)
            activity.focusAndClick(R.id.startRecordingButton)
            assertEquals(R.id.stopRecordingButton, activity.currentFocus?.id)
        }
        awaitActivity(scenario) { activity ->
            activity.textOf(R.id.recordingStatus).contains("录音中") &&
                activity.textOf(R.id.audioMetrics).contains("16000 Hz")
        }
        Thread.sleep(RECORDING_DURATION_MS)
        scenario.onActivity { activity ->
            assertTrue(activity.textOf(R.id.videoMetrics).startsWith("NV21 视频：--"))
            assertFalse(activity.findViewById<View>(R.id.saveFrameButton).isClickable)
            activity.focusAndClick(R.id.stopRecordingButton)
        }
        awaitActivity(scenario) { activity ->
            activity.textOf(R.id.statusTitle) == "准备原始媒体采集" &&
                activity.textOf(R.id.recordingStatus).contains("已保存") &&
                activity.findViewById<View>(R.id.playRecordingButton).isClickable
        }
        scenario.onActivity { activity ->
            val path = activity.textOf(R.id.wavPath).removePrefix("WAV：")
            assertTrue(File(path).length() > WAV_HEADER_BYTES)

            // The capture service is cooling down after the previous stop.
            activity.focusAndClick(R.id.startRecordingButton)
            assertTrue(activity.textOf(R.id.recordingStatus).contains("正在准备麦克风"))
            activity.focusAndClick(R.id.stopRecordingButton)
        }
        Thread.sleep(6_000L)
        scenario.onActivity { activity ->
            assertEquals("准备原始媒体采集", activity.textOf(R.id.statusTitle))
            assertTrue(activity.textOf(R.id.recordingStatus).contains("已保存"))
            assertTrue(activity.findViewById<View>(R.id.playRecordingButton).isClickable)
        }
        val playback = launchPlayback(scenario)
        awaitPlayback(playback) { activity ->
            val progress = activity.findViewById<ProgressBar>(R.id.playbackProgress)
            activity.textOf(R.id.playbackTitle) == activity.getString(R.string.playback_complete) &&
                progress.max > 1 && progress.progress == progress.max
        }
        instrumentation.runOnMainSync {
            val finished = playback.findViewById<Button>(R.id.stopPlaybackButton)
            assertEquals(playback.getString(R.string.playback_return), finished.text.toString())
            val (elapsed, duration) = playback.textOf(R.id.playbackTime).split(" / ")
            assertEquals(duration, elapsed)
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        awaitActivity(scenario) { it.textOf(R.id.playbackStatus).contains("可以播放") }

        scenario.close()
    }

    private fun launchPlayback(scenario: ActivityScenario<MediaCaptureActivity>): RecordingPlaybackActivity {
        val monitor = instrumentation.addMonitor(RecordingPlaybackActivity::class.java.name, null, false)
        try {
            scenario.onActivity { it.focusAndClick(R.id.playRecordingButton) }
            return checkNotNull(
                instrumentation.waitForMonitorWithTimeout(monitor, WAIT_TIMEOUT_MS) as? RecordingPlaybackActivity,
            ) { "录音回放页未打开" }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun awaitPlayback(
        activity: RecordingPlaybackActivity,
        condition: (RecordingPlaybackActivity) -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + WAIT_TIMEOUT_MS
        var matched = false
        while (!matched && System.currentTimeMillis() < deadline) {
            instrumentation.runOnMainSync { matched = condition(activity) }
            if (!matched) Thread.sleep(POLL_INTERVAL_MS)
        }
        assertTrue("Timed out waiting for playback progress", matched)
    }

    private fun MediaCaptureActivity.assertFocusCycle() {
        val expected = listOf(
            R.id.videoEnabled,
            R.id.audioEnabled,
            R.id.startButton,
            R.id.stopButton,
            R.id.saveFrameButton,
            R.id.startRecordingButton,
            R.id.stopRecordingButton,
            R.id.playRecordingButton,
            R.id.savedPathsButton,
            R.id.captureDetailsButton,
        )
        assertTrue(findViewById<View>(expected.first()).requestFocus())
        for (id in expected.drop(1) + expected.first()) {
            swipeAndAssertFocus(KeyEvent.KEYCODE_DPAD_RIGHT, id)
        }
        for (id in expected.reversed()) {
            swipeAndAssertFocus(KeyEvent.KEYCODE_DPAD_LEFT, id)
        }
    }

    private fun Activity.pressKey(key: Int) {
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
        assertTrue(dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
    }

    private fun MediaCaptureActivity.swipeAndAssertFocus(key: Int, expectedId: Int) {
        pressKey(key)
        if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            // The attached Glass3 emits this second key after the right swipe.
            pressKey(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        assertEquals(resources.getResourceEntryName(expectedId), expectedId, currentFocus?.id)
    }

    private fun MediaCaptureActivity.assertUnavailable(id: Int, hint: Int) {
        assertFalse(findViewById<View>(id).isClickable)
        assertEquals(getString(R.string.capture_unavailable_hint, getString(hint)), textOf(R.id.actionHint))
        pressKey(KeyEvent.KEYCODE_ENTER)
        assertEquals(id, currentFocus?.id)
        assertEquals("准备原始媒体采集", textOf(R.id.statusTitle))
    }

    private fun MediaCaptureActivity.focusAndClick(id: Int) {
        val button = findViewById<View>(id)
        assertTrue(button.isClickable)
        assertTrue(button.requestFocus())
        pressKey(KeyEvent.KEYCODE_ENTER)
    }

    private fun awaitActivity(
        scenario: ActivityScenario<MediaCaptureActivity>,
        condition: (MediaCaptureActivity) -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + WAIT_TIMEOUT_MS
        var matched = false
        while (!matched && System.currentTimeMillis() < deadline) {
            scenario.onActivity { matched = condition(it) }
            if (!matched) Thread.sleep(POLL_INTERVAL_MS)
        }
        assertTrue("Timed out waiting for Glass3 media state", matched)
    }

    private fun Activity.textOf(id: Int): String =
        findViewById<TextView>(id).text.toString()

    private fun currentMediaFiles(): Set<String> {
        val context = androidx.test.platform.app.InstrumentationRegistry
            .getInstrumentation()
            .targetContext
        return listOfNotNull(
            context.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES),
            context.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC),
        ).flatMap { directory ->
            directory.listFiles()?.filter(File::isFile).orEmpty()
        }.mapTo(linkedSetOf()) { it.absolutePath }
    }

    private companion object {
        const val WAIT_TIMEOUT_MS = 15_000L
        const val POLL_INTERVAL_MS = 100L
        const val RECORDING_DURATION_MS = 1_500L
        const val WAV_HEADER_BYTES = 44L
    }
}
