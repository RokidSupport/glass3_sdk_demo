package com.rokid.glass.mediastream.sender.capture

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.util.Log
import android.view.KeyEvent
import androidx.core.view.isVisible
import com.rokid.glass.mediastream.sender.R
import com.rokid.glass.mediastream.sender.databinding.ActivityRecordingPlaybackBinding
import com.rokid.glass.mediastream.sender.ui.GlassControlsActivity
import java.io.File

/** Owns local WAV playback for the lifetime of the foreground player page. */
class RecordingPlaybackActivity : GlassControlsActivity() {
    private lateinit var binding: ActivityRecordingPlaybackBinding
    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var durationMs = 0
    private var positionMs = 0
    private var resultTitle = R.string.playback_stopped

    private val updateProgress = object : Runnable {
        override fun run() {
            val playing = player ?: return
            try {
                positionMs = playing.currentPosition.coerceIn(0, durationMs)
                renderProgress()
                mainHandler.postDelayed(this, PROGRESS_INTERVAL_MS)
            } catch (error: IllegalStateException) {
                failPlayback(error)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRecordingPlaybackBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.stopPlaybackButton.setOnClickListener {
            releasePlayer()
            finish()
        }
        binding.stopPlaybackButton.requestFocus()

        positionMs = savedInstanceState?.getInt(KEY_POSITION) ?: 0
        durationMs = savedInstanceState?.getInt(KEY_DURATION) ?: 0
        renderProgress()
        if (savedInstanceState == null) {
            preparePlayback(intent.getStringExtra(EXTRA_PATH))
        } else {
            showResult(savedInstanceState.getInt(KEY_RESULT_TITLE, R.string.playback_stopped))
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = when (event.keyCode) {
        // Some Glass3 firmware follows horizontal gestures with a vertical key.
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> true
        else -> super.dispatchKeyEvent(event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(KEY_POSITION, positionMs)
        outState.putInt(KEY_DURATION, durationMs)
        outState.putInt(KEY_RESULT_TITLE, resultTitle)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        if (player != null) {
            releasePlayer()
            if (!isFinishing) showResult(R.string.playback_stopped)
        }
        super.onStop()
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }

    private fun preparePlayback(path: String?) {
        if (path == null) {
            failPlayback()
            return
        }
        binding.root.keepScreenOn = true
        try {
            val audio = MediaPlayer()
            player = audio
            audio.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            audio.setDataSource(path)
            audio.setOnPreparedListener { prepared ->
                if (player !== prepared || isFinishing) return@setOnPreparedListener
                try {
                    durationMs = prepared.duration.coerceAtLeast(0)
                    prepared.start()
                    binding.playbackTitle.setText(R.string.playback_playing)
                    updateProgress.run()
                } catch (error: IllegalStateException) {
                    failPlayback(error)
                }
            }
            audio.setOnCompletionListener { completed ->
                if (player !== completed || isFinishing) return@setOnCompletionListener
                positionMs = durationMs
                renderProgress()
                releasePlayer()
                showResult(R.string.playback_complete)
            }
            audio.setOnErrorListener { failed, what, extra ->
                if (player === failed && !isFinishing) {
                    Log.w(TAG, "WAV playback failed: what=$what extra=$extra")
                    failPlayback()
                }
                true
            }
            audio.prepareAsync()
        } catch (error: Exception) {
            failPlayback(error)
        }
    }

    private fun renderProgress() {
        binding.playbackProgress.max = durationMs.coerceAtLeast(1)
        binding.playbackProgress.progress = positionMs
        val elapsed = DateUtils.formatElapsedTime(positionMs / 1_000L)
        val duration = if (durationMs > 0) DateUtils.formatElapsedTime(durationMs / 1_000L)
        else getString(R.string.playback_unknown_time)
        val time = getString(R.string.playback_time, elapsed, duration)
        if (binding.playbackTime.text != time) binding.playbackTime.text = time
    }

    private fun failPlayback(error: Exception? = null) {
        if (error != null) Log.w(TAG, "Could not play WAV", error)
        releasePlayer()
        showResult(R.string.playback_failed)
    }

    private fun releasePlayer() {
        mainHandler.removeCallbacks(updateProgress)
        binding.root.keepScreenOn = false
        val active = player ?: return
        player = null
        active.setOnPreparedListener(null)
        active.setOnCompletionListener(null)
        active.setOnErrorListener(null)
        active.release()
    }

    private fun showResult(title: Int) {
        resultTitle = title
        if (title == R.string.playback_failed) setResult(RESULT_FAILED)
        binding.playbackError.isVisible = title == R.string.playback_failed
        binding.playbackTitle.setText(title)
        binding.stopPlaybackButton.setText(R.string.playback_return)
    }

    companion object {
        internal const val RESULT_FAILED = RESULT_FIRST_USER
        private const val EXTRA_PATH = "recording_path"
        private const val KEY_POSITION = "playback_position"
        private const val KEY_DURATION = "playback_duration"
        private const val KEY_RESULT_TITLE = "playback_result_title"
        private const val PROGRESS_INTERVAL_MS = 250L
        private const val TAG = "GlassRecordingPlayback"

        internal fun intent(context: Context, file: File): Intent =
            Intent(context, RecordingPlaybackActivity::class.java).putExtra(EXTRA_PATH, file.absolutePath)
    }
}
