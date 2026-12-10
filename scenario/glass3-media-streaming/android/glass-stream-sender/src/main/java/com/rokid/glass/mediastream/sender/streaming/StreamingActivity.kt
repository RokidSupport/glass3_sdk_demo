package com.rokid.glass.mediastream.sender.streaming

import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import com.rokid.glass.mediastream.capture.MediaErrorCode
import com.rokid.glass.mediastream.capture.MediaFailureCatalog
import com.rokid.glass.mediastream.sender.R
import com.rokid.glass.mediastream.sender.databinding.ActivityStreamingBinding
import com.rokid.glass.mediastream.sender.databinding.PanelReceiverScanBinding
import com.rokid.glass.mediastream.sender.pairing.ReceiverEndpoint
import com.rokid.glass.mediastream.sender.pairing.ReceiverQrScanner
import com.rokid.glass.mediastream.sender.permission.MediaPermissionCoordinator
import com.rokid.glass.mediastream.sender.ui.GlassControlsActivity
import com.rokid.glass.mediastream.sender.ui.GlassVoiceCommands
import com.rokid.glass.mediastream.streaming.GlassMediaStreamer
import com.rokid.glass.mediastream.streaming.StreamingOptions
import com.rokid.glass.mediastream.streaming.StreamingState
import com.rokid.glass.mediastream.streaming.StreamingStatus

class StreamingActivity : GlassControlsActivity() {
    private lateinit var binding: ActivityStreamingBinding
    private lateinit var streamer: GlassMediaStreamer
    private lateinit var permissions: MediaPermissionCoordinator
    private lateinit var voice: GlassVoiceCommands
    private lateinit var preferences: SharedPreferences
    private val model = StreamingScreenModel()
    private var status = StreamingStatus(StreamingState.IDLE)
    private var endpoint: ReceiverEndpoint? = null
    private var scanner: ReceiverQrScanner? = null
    private var permissionRequest: Any? = null
    private var localError: String? = null
    private var detailsOpen = false
    private var stopped = false
    private val scanBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeScanner()
    }

    private enum class MediaMode(val label: Int, val video: Boolean, val audio: Boolean) {
        BOTH(R.string.mode_both, true, true),
        VIDEO(R.string.mode_video, true, false),
        AUDIO(R.string.mode_audio, false, true),
    }

    private var mode = MediaMode.BOTH

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStreamingBinding.inflate(layoutInflater)
        // ScrollView makes itself focusable in its constructor. Temple keys should land on actions.
        binding.streamPage.isFocusable = false
        setContentView(binding.root)

        preferences = getSharedPreferences("media_streaming_settings", MODE_PRIVATE)
        endpoint = ReceiverEndpoint.parse(
            savedInstanceState?.getString(KEY_ENDPOINT)
                ?: preferences.getString(KEY_SUCCESSFUL_SERVER_URL, null),
        )
        mode = MediaMode.entries[savedInstanceState?.getInt(KEY_MODE) ?: 0]
        streamer = GlassMediaStreamer.create(applicationContext)
        permissions = MediaPermissionCoordinator.register(this)
        voice = GlassVoiceCommands(this, ::render)
        voice.bind()

        binding.scanButton.setOnClickListener { requestScan() }
        binding.startButton.setOnClickListener { requestStreaming() }
        binding.stopButton.setOnClickListener { streamer.stop() }
        binding.modeButton.setOnClickListener {
            mode = MediaMode.entries[(mode.ordinal + 1) % MediaMode.entries.size]
            render()
        }
        binding.detailsButton.setOnClickListener {
            detailsOpen = !detailsOpen
            render()
            if (detailsOpen) {
                binding.metricsStatus.post {
                    val metrics = binding.metricsStatus
                    metrics.requestRectangleOnScreen(Rect(0, 0, metrics.width, metrics.height))
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, scanBackCallback)
        render()
    }

    override fun onStart() {
        super.onStart()
        stopped = false
    }

    override fun onResume() {
        super.onResume()
        voice.resume(listOf(
            GlassVoiceCommands.Command("扫一扫", "sao yi sao") { clickByVoice(binding.scanButton) },
            GlassVoiceCommands.Command("重新扫码", "chong xin sao ma") { clickByVoice(binding.scanButton) },
            GlassVoiceCommands.Command("重试传输", "chong shi chuan shu") { clickByVoice(binding.startButton) },
            GlassVoiceCommands.Command("开始传输", "kai shi chuan shu") { clickByVoice(binding.startButton) },
            GlassVoiceCommands.Command("停止传输", "ting zhi chuan shu") { clickByVoice(binding.stopButton) },
            GlassVoiceCommands.Command("取消扫码", "qu xiao sao ma") {
                if (hasWindowFocus()) closeScanner()
            },
        ))
    }

    override fun onPause() {
        voice.pause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_ENDPOINT, endpoint?.url)
        outState.putInt(KEY_MODE, mode.ordinal)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        stopped = true
        permissionRequest = null
        closeScanner()
        streamer.stop()
        super.onStop()
    }

    override fun onDestroy() {
        streamer.release()
        voice.close()
        super.onDestroy()
    }

    private fun clickByVoice(button: View) {
        if (hasWindowFocus() && scanner == null && button.isShown && button.isEnabled) {
            button.performClick()
        }
    }

    private fun requestScan() = withPermissions(video = true, audio = false, ::openScanner)

    private fun openScanner() {
        val panel = PanelReceiverScanBinding.inflate(layoutInflater, binding.root, false)
        binding.streamPage.isVisible = false
        binding.root.addView(panel.root)
        scanBackCallback.isEnabled = true
        val session = ReceiverQrScanner(
            panel,
            onIdentified = { receiver ->
                endpoint = receiver
                status = streamer.currentStatus()
                localError = null
                closeScanner()
                binding.startButton.requestFocus()
            },
            onFailure = { error ->
                Log.w(TAG, "QR scanner failed: $error")
                localError = getString(R.string.scan_camera_failed)
                closeScanner()
                binding.scanButton.requestFocus()
            },
        )
        scanner = session
        panel.cancelScan.setOnClickListener { closeScanner() }
        panel.cancelScan.requestFocus()
        session.start()
        render()
    }

    private fun closeScanner() {
        scanner?.close()
        scanner = null
        scanBackCallback.isEnabled = false
        binding.streamPage.isVisible = true
        render()
    }

    private fun requestStreaming() {
        val receiver = endpoint ?: return
        val options = StreamingOptions(
            serverUrl = receiver.url,
            videoEnabled = mode.video,
            audioEnabled = mode.audio,
        )
        withPermissions(mode.video, mode.audio) {
            try {
                streamer.start(options) { updateStatus(it, receiver) }
                render()
            } catch (error: IllegalArgumentException) {
                Log.w(TAG, "Invalid receiver address", error)
                localError = getString(R.string.scan_invalid_code)
                render()
            }
        }
    }

    private fun withPermissions(video: Boolean, audio: Boolean, onGranted: () -> Unit) {
        if (stopped || isFinishing || permissionRequest != null) return
        val request = Any()
        permissionRequest = request
        localError = null
        render()

        fun finish(granted: Boolean) {
            if (permissionRequest !== request || isFinishing || isDestroyed) return
            permissionRequest = null
            if (granted) {
                onGranted()
            } else {
                val failure = MediaFailureCatalog.forCode(MediaErrorCode.PERMISSION_REQUIRED)
                localError = getString(R.string.permission_denied, failure.code.name)
                render()
            }
        }

        try {
            if (!permissions.request(video, audio, { finish(true) }, { finish(false) })) {
                finish(false)
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Media permission request failed", error)
            finish(false)
        }
    }

    private fun updateStatus(next: StreamingStatus, receiver: ReceiverEndpoint) = runOnUiThread {
        if (isDestroyed || isFinishing) return@runOnUiThread
        val changed = status.state != next.state || status.failure != next.failure
        if (changed) {
            next.failure?.let { Log.w(TAG, "${it.code}: ${it.technicalMessage}", it.cause) }
            if (next.state == StreamingState.STREAMING) {
                preferences.edit().putString(KEY_SUCCESSFUL_SERVER_URL, receiver.url).apply()
            }
        }
        status = next
        render()
    }

    private fun render() {
        val view = model.render(status)
        val ready = endpoint != null
        val streaming = status.state == StreamingState.STREAMING
        val inputs = view.inputsEnabled && permissionRequest == null
        binding.statusTitle.text = if (status.state == StreamingState.IDLE && ready) {
            getString(R.string.receiver_ready)
        } else {
            view.title
        }
        binding.receiverAddress.apply {
            text = endpoint?.authority
            isVisible = ready && view.inputsEnabled
        }
        binding.actionHint.text = when {
            permissionRequest != null -> getString(R.string.permission_pending)
            status.state == StreamingState.IDLE && ready -> getString(R.string.confirm_stream_hint)
            streaming -> getString(R.string.sending_mode, getString(mode.label))
            else -> view.actionHint
        }
        binding.errorStatus.text = localError ?: view.errorText
        binding.errorStatus.isVisible = !binding.errorStatus.text.isNullOrBlank()

        binding.startButton.isVisible = view.startEnabled && ready
        binding.startButton.isEnabled = inputs
        binding.startButton.setText(if (view.retryEnabled) R.string.retry_stream else R.string.start_stream)
        binding.scanButton.isVisible = view.startEnabled
        binding.scanButton.isEnabled = inputs
        binding.scanButton.setText(if (ready) R.string.scan_again else R.string.scan_receiver)
        binding.stopButton.isVisible = view.stopEnabled
        binding.modeButton.isVisible = view.inputsEnabled && ready
        binding.modeButton.isEnabled = inputs
        binding.modeButton.text = getString(R.string.select_mode, getString(mode.label))

        if (!streaming) detailsOpen = false
        binding.detailsButton.isVisible = streaming
        binding.detailsButton.setText(if (detailsOpen) R.string.hide_stream_details else R.string.show_stream_details)
        binding.metricsStatus.isVisible = streaming && detailsOpen
        if (binding.metricsStatus.isVisible) binding.metricsStatus.text = view.metricsText
        val voiceHint = when {
            view.stopEnabled -> R.string.voice_stop
            ready && inputs -> R.string.voice_start
            inputs -> R.string.voice_scan
            else -> null
        }
        binding.voiceHint.isVisible = voiceHint != null && voice.available
        voiceHint?.let(binding.voiceHint::setText)
        binding.root.keepScreenOn = scanner != null || view.keepScreenOn
        if (scanner == null && currentFocus?.let { it.isShown && it.isEnabled && it.isClickable } != true) {
            listOf(binding.stopButton, binding.startButton, binding.scanButton)
                .firstOrNull { it.isShown && it.isEnabled }?.requestFocus()
        }
    }

    private companion object {
        const val TAG = "GlassMediaStream"
        const val KEY_SUCCESSFUL_SERVER_URL = "successful_server_url"
        const val KEY_ENDPOINT = "receiver_endpoint"
        const val KEY_MODE = "media_mode"
    }
}
