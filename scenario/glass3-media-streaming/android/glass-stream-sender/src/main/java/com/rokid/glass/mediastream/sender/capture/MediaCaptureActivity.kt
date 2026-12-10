package com.rokid.glass.mediastream.sender.capture

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.rokid.glass.mediastream.capture.AudioFrameListener
import com.rokid.glass.mediastream.capture.CaptureOptions
import com.rokid.glass.mediastream.capture.CaptureState
import com.rokid.glass.mediastream.capture.CaptureStatus
import com.rokid.glass.mediastream.capture.CaptureStatusListener
import com.rokid.glass.mediastream.capture.GlassMediaCapture
import com.rokid.glass.mediastream.capture.MediaErrorCode
import com.rokid.glass.mediastream.capture.MediaFailure
import com.rokid.glass.mediastream.capture.MediaFailureCatalog
import com.rokid.glass.mediastream.capture.PcmFrame
import com.rokid.glass.mediastream.capture.VideoFrameListener
import com.rokid.glass.mediastream.sender.R
import com.rokid.glass.mediastream.sender.databinding.ActivityMediaCaptureBinding
import com.rokid.glass.mediastream.sender.permission.MediaPermissionCoordinator
import com.rokid.glass.mediastream.sender.ui.GlassControlsActivity
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 将生命周期请求入队时的同步异常限制在页面边界内。
 *
 * [GlassMediaCapture.stop] 和 [GlassMediaCapture.release] 返回仅表示请求已接收，不表示设备已经
 * 清理完毕。实际清理结果由状态回调报告；本函数只避免同步请求异常导致 Activity 崩溃。
 */
internal fun runCaptureCleanup(
    action: () -> Unit,
    onFailure: (Throwable) -> Unit,
): Boolean = try {
    action()
    true
} catch (error: Throwable) {
    onFailure(error)
    false
}

internal fun captureCleanupFailure(error: Throwable): MediaFailure =
    MediaFailureCatalog.forCode(MediaErrorCode.SDK_DISCONNECTED).copy(
        technicalMessage = "Media capture cleanup failed: ${error.message.orEmpty()}",
        cause = error,
    )

/**
 * 验证 Glass3 原始 NV21 视频和 PCM 音频是否真实可用。
 *
 * 除实时格式、帧数和音量外，本页还提供两个端到端检查：把“下一帧”保存为 JPEG，以及把
 * PCM 录成标准 WAV 后在停止采集时播放。SDK 帧不会跨越回调生命周期：只有用户请求截图时
 * 才在回调内复制一次 NV21；PCM 录音也只向有界队列提交副本，所有磁盘操作都在后台完成。
 */
class MediaCaptureActivity : GlassControlsActivity() {
    private lateinit var binding: ActivityMediaCaptureBinding
    private lateinit var captureControls: List<View>
    private var pendingConfirm: Pair<Int, View>? = null
    private var captureActionHint = ""
    private var informationReturnFocus: View? = null
    private val closeInformationOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeInformation()
    }
    private lateinit var picturesDirectory: String
    private lateinit var musicDirectory: String
    private lateinit var capture: GlassMediaCapture
    private lateinit var permissionCoordinator: MediaPermissionCoordinator
    private lateinit var launchPlayback: ActivityResultLauncher<Intent>
    private var permissionRequest: Any? = null
    private var recordingOwnsCapture = false

    private val screenModel = MediaCaptureScreenModel()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val snapshotWriter by lazy { Nv21SnapshotWriter(applicationContext) }
    private val snapshotExecutor = boundedIoExecutor("Glass3-SnapshotIo", capacity = 1)
    private val recordingExecutor = boundedIoExecutor("Glass3-RecordingIo", capacity = 2)
    private val captureCallbacks = CaptureCallbackGate()
    private val hasVideoFrame = AtomicBoolean(false)
    private val latestDbfs = AtomicReference<Double?>(null)
    private val actualPcmFormat = AtomicReference<PcmFormat?>(null)
    private val snapshotState = AtomicReference(SnapshotState.UNAVAILABLE)
    private val recordingState = AtomicReference(RecordingState.IDLE)
    private val playbackState = AtomicReference(PlaybackState.UNAVAILABLE)
    private val activeRecorder = AtomicReference<WavRecorder?>(null)

    @Volatile
    private var currentStatus = CaptureStatus(CaptureState.IDLE)

    @Volatile
    private var videoSelected = true

    @Volatile
    private var audioSelected = true

    private var wavFile: File? = null
    private var jpegFile: File? = null
    private var localMessage: String? = null

    @Volatile
    private var destroyed = false

    @Volatile
    private var foreground = false

    private var metricRefreshScheduled = false

    private val metricRefresh = object : Runnable {
        override fun run() {
            metricRefreshScheduled = false
            if (destroyed || !::capture.isInitialized) return
            val status = try {
                capture.currentStatus()
            } catch (error: Throwable) {
                Log.e(LOG_TAG, "读取媒体采集统计失败", error)
                localMessage = "读取实时统计失败，请停止后重试"
                renderCurrentState()
                return
            }
            updateCaptureStatus(status)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMediaCaptureBinding.inflate(layoutInflater)
        captureControls = listOf(
            binding.videoEnabled,
            binding.audioEnabled,
            binding.startButton,
            binding.stopButton,
            binding.saveFrameButton,
            binding.startRecordingButton,
            binding.stopRecordingButton,
            binding.playRecordingButton,
            binding.savedPathsButton,
            binding.captureDetailsButton,
        )
        captureControls.forEach { control ->
            control.setOnFocusChangeListener { view, hasFocus ->
                if (hasFocus) renderActionHint(view)
            }
        }
        binding.captureOverview.isFocusable = false
        binding.informationScroll.isFocusable = false
        setContentView(binding.root)
        picturesDirectory = externalDirectoryPath(Environment.DIRECTORY_PICTURES)
        musicDirectory = externalDirectoryPath(Environment.DIRECTORY_MUSIC)
        onBackPressedDispatcher.addCallback(this, closeInformationOnBack)

        capture = GlassMediaCapture.create(applicationContext)
        permissionCoordinator = MediaPermissionCoordinator.register(this)
        launchPlayback = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            playbackState.set(when {
                result.resultCode == RecordingPlaybackActivity.RESULT_FAILED -> PlaybackState.ERROR
                wavFile?.isFile == true -> PlaybackState.READY
                else -> PlaybackState.UNAVAILABLE
            })
            if (playbackState.get() == PlaybackState.ERROR) {
                localMessage = getString(R.string.playback_error_message)
            }
            renderCurrentState()
        }
        binding.startButton.onCaptureClick { requestPermissionsAndStart() }
        binding.stopButton.onCaptureClick { stopCapture() }
        binding.saveFrameButton.onCaptureClick { requestSnapshot() }
        binding.startRecordingButton.onCaptureClick { requestRecording() }
        binding.stopRecordingButton.onCaptureClick { stopRecording() }
        binding.playRecordingButton.onCaptureClick { playRecording() }
        binding.savedPathsButton.setOnClickListener { showInformation(showPaths = true, source = it) }
        binding.captureDetailsButton.setOnClickListener { showInformation(showPaths = false, source = it) }
        binding.returnToCaptureButton.setOnClickListener { closeInformation() }

        renderCurrentState()
        binding.videoEnabled.requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val step = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
            KeyEvent.KEYCODE_DPAD_LEFT -> -1
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> return confirmControl(event)
            // Glass3 can emit DPAD_DOWN after DPAD_RIGHT in the same swipe.
            // Consume vertical keys so they cannot click or move focus a second time.
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> return true
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            pendingConfirm = null
            if (closeInformationOnBack.isEnabled) {
                val scroll = binding.informationScroll
                val overlap = (24 * resources.displayMetrics.density).toInt()
                scroll.scrollBy(0, step * (scroll.height - overlap).coerceAtLeast(1))
            } else {
                moveCaptureFocus(currentFocus, step)
            }
        }
        return true
    }

    private fun confirmControl(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            pendingConfirm = currentFocus
                ?.takeIf { (it in captureControls || it === binding.returnToCaptureButton) && it.isClickable }
                ?.let { event.keyCode to it }
        } else if (event.action == KeyEvent.ACTION_UP) {
            val pressed = pendingConfirm
            if (pressed?.first == event.keyCode) {
                pendingConfirm = null
                val target = pressed.second
                if (!event.isCanceled && target === currentFocus && target.isClickable) {
                    target.performClick()
                }
            }
        }
        return true
    }

    private fun showInformation(showPaths: Boolean, source: View) {
        informationReturnFocus = source
        closeInformationOnBack.isEnabled = true
        binding.informationTitle.setText(if (showPaths) R.string.capture_saved_paths else R.string.capture_details)
        binding.savedPathsPanel.isVisible = showPaths
        binding.captureDetailsPanel.isVisible = !showPaths
        binding.captureOverview.isVisible = false
        binding.captureInformation.isVisible = true
        binding.informationScroll.scrollTo(0, 0)
        binding.returnToCaptureButton.requestFocus()
    }

    private fun closeInformation() {
        closeInformationOnBack.isEnabled = false
        binding.captureInformation.isVisible = false
        binding.captureOverview.isVisible = true
        informationReturnFocus?.requestFocus()
        informationReturnFocus = null
    }

    private fun externalDirectoryPath(type: String): String =
        getExternalFilesDir(type)?.absolutePath ?: getString(R.string.capture_path_unavailable)

    override fun onStart() {
        super.onStart()
        foreground = true
    }

    override fun onStop() {
        foreground = false
        pendingConfirm = null
        stopCapture()
        super.onStop()
    }

    override fun onDestroy() {
        destroyed = true
        foreground = false
        captureCallbacks.invalidate()
        cancelMetricRefresh()
        activeRecorder.getAndSet(null)?.let(::finalizeRecorderAfterDestroy)
        if (::capture.isInitialized) {
            runCaptureCleanup(
                action = capture::release,
                onFailure = { error ->
                    val failure = captureCleanupFailure(error)
                    Log.e(LOG_TAG, "${failure.code}: ${failure.technicalMessage}", error)
                },
            )
        }
        snapshotExecutor.shutdown()
        recordingExecutor.shutdown()
        super.onDestroy()
    }

    private fun requestPermissionsAndStart() {
        val requestedVideo = binding.videoEnabled.isChecked
        val requestedAudio = binding.audioEnabled.isChecked
        if (!requestedVideo && !requestedAudio) {
            showInputError("请至少选择视频或音频中的一项")
            return
        }
        requestCapture(requestedVideo, requestedAudio)
    }

    private fun requestRecording() {
        when (currentStatus.state) {
            CaptureState.IDLE, CaptureState.ERROR ->
                requestCapture(requestedVideo = false, requestedAudio = true, recordingOnly = true)
            CaptureState.CAPTURING -> {
                val format = actualPcmFormat.get()
                if (format != null) startRecording(format)
                else showInputError("尚未收到有效 PCM 格式，请等待音频首帧")
            }
            else -> Unit
        }
    }

    private fun requestCapture(
        requestedVideo: Boolean,
        requestedAudio: Boolean,
        recordingOnly: Boolean = false,
    ) {
        if (!foreground || destroyed || permissionRequest != null) return
        cancelMetricRefresh()
        captureCallbacks.invalidate()
        val request = Any()
        permissionRequest = request
        if (recordingOnly) {
            recordingOwnsCapture = true
            recordingState.set(RecordingState.PREPARING)
        }
        localMessage = null
        renderCurrentState()

        fun finish(granted: Boolean) {
            if (permissionRequest !== request || !foreground || destroyed) return
            permissionRequest = null
            if (granted) {
                startCapture(requestedVideo, requestedAudio)
            } else {
                updateCaptureStatus(CaptureStatus(
                    CaptureState.ERROR,
                    failure = MediaFailureCatalog.forCode(MediaErrorCode.PERMISSION_REQUIRED),
                ))
            }
        }

        val accepted = try {
            permissionCoordinator.request(
                videoEnabled = requestedVideo,
                audioEnabled = requestedAudio,
                onGranted = { finish(true) },
                onDenied = { finish(false) },
            )
        } catch (error: RuntimeException) {
            Log.e(LOG_TAG, "请求媒体权限失败", error)
            finish(false)
            return
        }
        if (!accepted) {
            permissionRequest = null
            recordingOwnsCapture = false
            cancelPendingRecording()
            showInputError("权限请求正在处理中，请完成授权后再操作")
        }
    }

    private fun startCapture(requestedVideo: Boolean, requestedAudio: Boolean) {
        // 权限弹窗可能在页面退到后台后才返回；此时不能偷偷重新占用相机和麦克风。
        if (!foreground || destroyed) return
        val generation = captureCallbacks.begin()
        videoSelected = requestedVideo
        audioSelected = requestedAudio
        hasVideoFrame.set(false)
        latestDbfs.set(null)
        actualPcmFormat.set(null)
        snapshotState.set(SnapshotState.UNAVAILABLE)
        localMessage = null

        val videoListener = VideoFrameListener { frame ->
            if (destroyed || !captureCallbacks.acceptsFrame(generation)) return@VideoFrameListener
            hasVideoFrame.set(true)
            snapshotState.compareAndSet(SnapshotState.UNAVAILABLE, SnapshotState.READY)

            if (snapshotState.compareAndSet(SnapshotState.PENDING_FRAME, SnapshotState.SAVING)) {
                // copyData() 必须在 SDK 回调返回前调用，后台线程只接触独立副本。
                val ownedData = try {
                    frame.copyData()
                } catch (error: Throwable) {
                    Log.e(LOG_TAG, "复制 NV21 快照帧失败", error)
                    completeSnapshot(generation, null)
                    return@VideoFrameListener
                }
                submitSnapshot(generation, ownedData, frame.width, frame.height)
            }
        }.takeIf { requestedVideo }

        val audioListener = AudioFrameListener { frame ->
            if (destroyed || !captureCallbacks.acceptsFrame(generation)) return@AudioFrameListener
            latestDbfs.set(AudioLevelMeter.dbfs(frame.data))
            if (actualPcmFormat.get() == null) {
                actualPcmFormat.compareAndSet(null, frame.toPcmFormatOrNull())
            }

            val recorder = activeRecorder.get() ?: return@AudioFrameListener
            if (!recorder.append(frame) && activeRecorder.compareAndSet(recorder, null)) {
                recordingState.set(RecordingState.FINALIZING)
                finalizeRecorder(
                    recorder = recorder,
                    failureMessage = "PCM 数据格式发生变化或写入队列已满，本次录音未保存",
                )
            }
        }.takeIf { requestedAudio }

        try {
            capture.start(
                options = CaptureOptions(),
                videoListener = videoListener,
                audioListener = audioListener,
                statusListener = CaptureStatusListener { status ->
                    postCaptureStatus(generation, status)
                },
            )
        } catch (error: Throwable) {
            Log.e(LOG_TAG, "启动原始媒体采集失败", error)
            currentStatus = runCatching { capture.currentStatus() }.getOrElse {
                CaptureStatus(CaptureState.ERROR)
            }
            localMessage = "启动媒体采集失败，请查看 Logcat 中的 $LOG_TAG 日志"
            if (recordingOwnsCapture) stopCapture() else renderCurrentState()
        }
    }

    private fun stopCapture() {
        permissionRequest = null
        recordingOwnsCapture = false
        cancelPendingRecording()
        cancelMetricRefresh()
        captureCallbacks.stop()
        snapshotState.updateAndGet { state ->
            if (state == SnapshotState.PENDING_FRAME || state == SnapshotState.SAVING) {
                SnapshotState.UNAVAILABLE
            } else {
                state
            }
        }
        finishActiveRecording()
        if (!::capture.isInitialized) return

        val stopAccepted = runCaptureCleanup(
            action = capture::stop,
            onFailure = { error ->
                val failure = captureCleanupFailure(error)
                if (destroyed) {
                    Log.e(LOG_TAG, "${failure.code}: ${failure.technicalMessage}", error)
                } else {
                    currentStatus = CaptureStatus(CaptureState.ERROR, failure = failure)
                    renderCurrentState()
                }
            },
        )
        if (stopAccepted && !destroyed) {
            // Usually STOPPING here. The same session's later IDLE/ERROR callback
            // remains accepted, so buttons reopen only after real cleanup ends.
            currentStatus = runCatching { capture.currentStatus() }
                .getOrDefault(CaptureStatus(CaptureState.IDLE))
            renderCurrentState()
        }
    }

    private fun requestSnapshot() {
        val changed = snapshotState.compareAndSet(SnapshotState.READY, SnapshotState.PENDING_FRAME) ||
            snapshotState.compareAndSet(SnapshotState.SAVED, SnapshotState.PENDING_FRAME) ||
            snapshotState.compareAndSet(SnapshotState.ERROR, SnapshotState.PENDING_FRAME)
        if (!changed) return
        localMessage = null
        renderCurrentState()
    }

    private fun submitSnapshot(generation: Long, data: ByteArray, width: Int, height: Int) {
        try {
            snapshotExecutor.execute {
                val file = try {
                    snapshotWriter.write(data, width, height)
                } catch (error: Throwable) {
                    Log.e(LOG_TAG, "保存 NV21 快照失败", error)
                    null
                }
                completeSnapshot(generation, file)
            }
        } catch (error: RejectedExecutionException) {
            Log.e(LOG_TAG, "快照写入队列不可用", error)
            completeSnapshot(generation, null)
        }
    }

    private fun completeSnapshot(generation: Long, file: File?) {
        mainHandler.post {
            if (destroyed || !captureCallbacks.acceptsFrame(generation)) return@post
            if (file == null) {
                snapshotState.set(SnapshotState.ERROR)
                localMessage = "保存画面失败，请稍后重试"
            } else {
                jpegFile = file
                snapshotState.set(SnapshotState.SAVED)
                localMessage = "JPEG 已保存到应用专属目录"
                Log.i(LOG_TAG, "NV21 快照已保存：${file.absolutePath} (${file.length()} bytes)")
            }
            renderCurrentState()
        }
    }

    private fun startRecording(format: PcmFormat) {
        if (activeRecorder.get() != null) return

        val output = try {
            createWavOutputFile()
        } catch (error: Throwable) {
            Log.e(LOG_TAG, "创建 WAV 文件失败", error)
            recordingState.set(RecordingState.ERROR)
            playbackState.set(PlaybackState.UNAVAILABLE)
            wavFile = null
            localMessage = "无法创建应用专属录音文件"
            if (recordingOwnsCapture) stopCapture() else renderCurrentState()
            return
        }
        val recorder = WavRecorder()
        try {
            recorder.start(output, format)
        } catch (error: Throwable) {
            Log.e(LOG_TAG, "启动 PCM 录音失败", error)
            runCatching { recorder.close() }
            output.delete()
            recordingState.set(RecordingState.ERROR)
            playbackState.set(PlaybackState.UNAVAILABLE)
            wavFile = null
            localMessage = "启动 PCM 录音失败"
            if (recordingOwnsCapture) stopCapture() else renderCurrentState()
            return
        }

        wavFile = null
        recordingState.set(RecordingState.RECORDING)
        playbackState.set(PlaybackState.UNAVAILABLE)
        activeRecorder.set(recorder)
        localMessage = null
        Log.i(
            LOG_TAG,
            "PCM 录音已开始：${format.sampleRateHz} Hz / ${format.channelCount} ch / " +
                "${format.bitsPerSample} bit",
        )
        renderCurrentState()
    }

    private fun stopRecording() {
        if (recordingOwnsCapture) {
            stopCapture()
        } else {
            finishActiveRecording()
            renderCurrentState()
        }
    }

    private fun cancelPendingRecording() {
        val previous = if (wavFile == null) RecordingState.IDLE else RecordingState.READY
        recordingState.compareAndSet(RecordingState.PREPARING, previous)
    }

    private fun finishActiveRecording() {
        val recorder = activeRecorder.getAndSet(null) ?: return
        recordingState.set(RecordingState.FINALIZING)
        finalizeRecorder(recorder)
    }

    private fun finalizeRecorder(
        recorder: WavRecorder,
        failureMessage: String = "WAV 录音未能完整保存，请重试",
    ) {
        try {
            recordingExecutor.execute {
                val output = try {
                    recorder.stop()
                } catch (error: Throwable) {
                    Log.e(LOG_TAG, "完成 WAV 录音失败", error)
                    null
                } finally {
                    runCatching { recorder.close() }
                        .onFailure { Log.e(LOG_TAG, "关闭 WAV 录音器失败", it) }
                }
                mainHandler.post {
                    if (destroyed) return@post
                    if (output == null) {
                        wavFile = null
                        recordingState.set(RecordingState.ERROR)
                        playbackState.set(PlaybackState.UNAVAILABLE)
                        localMessage = failureMessage
                    } else {
                        wavFile = output
                        recordingState.set(RecordingState.READY)
                        playbackState.set(PlaybackState.READY)
                        localMessage = if (currentStatus.state == CaptureState.CAPTURING) {
                            "WAV 已保存，停止采集后可以播放"
                        } else {
                            "WAV 已保存"
                        }
                        Log.i(LOG_TAG, "WAV 录音已完成：${output.absolutePath} (${output.length()} bytes)")
                    }
                    if (recordingOwnsCapture) stopCapture() else renderCurrentState()
                }
            }
        } catch (error: RejectedExecutionException) {
            Log.e(LOG_TAG, "录音完成队列不可用", error)
            runCatching { recorder.close() }
            recordingState.set(RecordingState.ERROR)
            playbackState.set(PlaybackState.UNAVAILABLE)
            wavFile = null
            localMessage = failureMessage
            if (recordingOwnsCapture) stopCapture() else renderCurrentState()
        }
    }

    private fun finalizeRecorderAfterDestroy(recorder: WavRecorder) {
        try {
            recordingExecutor.execute {
                runCatching { recorder.close() }
                    .onFailure { Log.e(LOG_TAG, "页面退出后关闭 WAV 录音器失败", it) }
            }
        } catch (_: RejectedExecutionException) {
            runCatching { recorder.close() }
        }
    }

    private fun playRecording() {
        val file = wavFile?.takeIf { it.isFile && it.length() >= WAV_HEADER_BYTES }
        if (file == null) {
            playbackState.set(PlaybackState.ERROR)
            localMessage = "没有可播放的完整 WAV 文件"
            renderCurrentState()
            return
        }
        playbackState.set(PlaybackState.PLAYING)
        localMessage = null
        renderCurrentState()
        try {
            launchPlayback.launch(RecordingPlaybackActivity.intent(this, file))
        } catch (error: RuntimeException) {
            Log.e(LOG_TAG, "无法打开录音播放页", error)
            playbackState.set(PlaybackState.ERROR)
            localMessage = getString(R.string.playback_error_message)
            renderCurrentState()
        }
    }

    private fun postCaptureStatus(generation: Long, status: CaptureStatus) {
        runOnUiThread {
            if (destroyed || !captureCallbacks.acceptsStatus(generation, status.state)) return@runOnUiThread
            updateCaptureStatus(status)
        }
    }

    private fun updateCaptureStatus(status: CaptureStatus) {
        currentStatus = status
        if (recordingOwnsCapture) {
            when (status.state) {
                CaptureState.CAPTURING -> if (recordingState.get() == RecordingState.PREPARING) {
                    actualPcmFormat.get()?.let(::startRecording)
                }
                CaptureState.IDLE, CaptureState.ERROR, CaptureState.RELEASED -> {
                    recordingOwnsCapture = false
                    cancelPendingRecording()
                    finishActiveRecording()
                }
                else -> Unit
            }
        }
        renderCurrentState()
        if (status.state == CaptureState.PREPARING && currentFocus === binding.startButton) {
            binding.stopButton.requestFocus()
        }
        if (currentStatus.state == CaptureState.CAPTURING) scheduleMetricRefresh()
    }

    private fun renderCurrentState() {
        if (destroyed || !::binding.isInitialized) return
        currentStatus.failure
            ?.takeIf { it.technicalMessage.isNotBlank() || it.cause != null }
            ?.let { failure ->
                Log.e(LOG_TAG, "${failure.code}: ${failure.technicalMessage}", failure.cause)
            }
        val viewState = screenModel.render(
            MediaCaptureScreenInput(
                status = currentStatus,
                permissionPending = permissionRequest != null,
                videoSelected = videoSelected,
                audioSelected = audioSelected,
                hasVideoFrame = hasVideoFrame.get(),
                latestDbfs = latestDbfs.get(),
                recordingState = recordingState.get(),
                snapshotState = snapshotState.get(),
                playbackState = playbackState.get(),
                wavPath = wavFile?.absolutePath,
                jpegPath = jpegFile?.absolutePath,
                localMessage = localMessage,
            ),
        )

        val focusedBeforeRender = currentFocus
        val focusedWasEnabled = focusedBeforeRender?.isClickable == true
        binding.statusTitle.text = viewState.title
        captureActionHint = if (viewState.errorText != null) {
            getString(R.string.capture_details_error_hint)
        } else {
            viewState.actionHint
        }
        binding.videoMetrics.text = viewState.videoMetricsText
        binding.audioMetrics.text = viewState.audioMetricsText
        binding.recordingStatus.text = viewState.recordingStatusText
        binding.snapshotStatus.text = viewState.snapshotStatusText
        binding.playbackStatus.text = viewState.playbackStatusText
        binding.wavPath.setOptionalText(getString(R.string.capture_wav_path, viewState.wavPathText ?: musicDirectory))
        binding.jpegPath.setOptionalText(getString(R.string.capture_jpeg_path, viewState.jpegPathText ?: picturesDirectory))
        val savedLocations = buildList {
            if (viewState.jpegPathText != null) add(getString(R.string.capture_saved_jpeg_location))
            if (viewState.wavPathText != null) add(getString(R.string.capture_saved_wav_location))
        }
        binding.savedLocations.setOptionalText(savedLocations.joinToString("\n"))
        binding.localFileMessage.setOptionalText(viewState.localFileMessageText)
        binding.errorStatus.setOptionalText(viewState.errorText)
        binding.startButton.setActionAvailable(viewState.startEnabled)
        binding.stopButton.setActionAvailable(viewState.stopEnabled)
        binding.videoEnabled.setActionAvailable(viewState.mediaSelectionEnabled)
        binding.audioEnabled.setActionAvailable(viewState.mediaSelectionEnabled)
        binding.startRecordingButton.setActionAvailable(viewState.recordEnabled)
        binding.stopRecordingButton.setActionAvailable(viewState.stopRecordingEnabled)
        binding.saveFrameButton.setActionAvailable(viewState.saveFrameEnabled)
        binding.playRecordingButton.setActionAvailable(viewState.playEnabled)
        binding.root.keepScreenOn = viewState.keepScreenOn
        // 用户可以停留在暂不可用的按钮上查看提示。只有当前操作刚变为不可用时才自动交接焦点。
        if (focusedBeforeRender == null ||
            (focusedBeforeRender in captureControls && focusedWasEnabled && !focusedBeforeRender.isClickable)
        ) {
            moveCaptureFocus(focusedBeforeRender, step = 1, enabledOnly = true)
        }
        renderActionHint(currentFocus)
    }

    // Android skips disabled views when assigning key focus. Keep every control
    // focusable and expose its availability through clickability and appearance.
    private fun View.setActionAvailable(available: Boolean) {
        if (isActivated == !available && isClickable == available) return
        isClickable = available
        isActivated = !available
        ViewCompat.setStateDescription(this, if (available) null else getString(R.string.capture_unavailable))
    }

    private fun View.onCaptureClick(action: () -> Unit) {
        setOnClickListener {
            if (isClickable) action()
        }
    }

    private fun moveCaptureFocus(from: View?, step: Int, enabledOnly: Boolean = false) {
        val fromIndex = captureControls.indexOf(from)
        val startIndex = if (fromIndex == -1 && step < 0) 0 else fromIndex
        for (offset in 1..captureControls.size) {
            val index = Math.floorMod(startIndex + offset * step, captureControls.size)
            val target = captureControls[index]
            if (enabledOnly && (!target.isClickable || target === binding.savedPathsButton ||
                    target === binding.captureDetailsButton)
            ) continue
            if (target.isShown && target.requestFocus()) return
        }
    }

    private fun renderActionHint(focused: View?) {
        val unavailable = if (focused?.isClickable == false) {
            when (focused.id) {
                R.id.stopButton -> R.string.capture_hint_stop
                R.id.saveFrameButton -> R.string.capture_hint_snapshot
                R.id.startRecordingButton -> if (currentStatus.state == CaptureState.CAPTURING && !audioSelected) {
                    R.string.capture_hint_record_video_only
                } else {
                    R.string.capture_hint_record
                }
                R.id.stopRecordingButton -> R.string.capture_hint_stop_record
                R.id.playRecordingButton -> R.string.capture_hint_play
                else -> R.string.capture_hint_busy
            }
        } else {
            null
        }
        val hint = when {
            unavailable != null -> getString(R.string.capture_unavailable_hint, getString(unavailable))
            focused === binding.startRecordingButton && currentStatus.state != CaptureState.CAPTURING ->
                getString(R.string.capture_hint_record_direct)
            focused === binding.stopRecordingButton && recordingState.get() == RecordingState.PREPARING ->
                getString(R.string.capture_hint_cancel_record)
            focused === binding.stopRecordingButton ->
                getString(R.string.capture_hint_finish_record)
            focused === binding.videoEnabled || focused === binding.audioEnabled ->
                getString(R.string.capture_toggle_hint)
            focused in captureControls -> getString(R.string.capture_confirm_hint, captureActionHint)
            else -> captureActionHint
        }
        if (binding.actionHint.text != hint) binding.actionHint.text = hint
    }

    private fun showInputError(message: String) {
        localMessage = message
        renderCurrentState()
    }

    private fun createWavOutputFile(): File {
        val musicDirectory = requireNotNull(getExternalFilesDir(Environment.DIRECTORY_MUSIC)) {
            "应用专属 Music 目录不可用"
        }
        check(musicDirectory.isDirectory || musicDirectory.mkdirs()) {
            "无法创建应用专属 Music 目录"
        }
        return File.createTempFile(
            "glass3-audio-${System.currentTimeMillis()}-",
            ".wav",
            musicDirectory,
        ).absoluteFile
    }

    private fun PcmFrame.toPcmFormatOrNull(): PcmFormat? = runCatching {
        PcmFormat(sampleRateHz, channelCount, bitsPerSample)
    }.onFailure {
        Log.e(LOG_TAG, "收到不支持的 PCM 格式", it)
    }.getOrNull()

    private fun android.widget.TextView.setOptionalText(value: String?) {
        val updated = value.orEmpty()
        if (text != updated) text = updated
        isVisible = updated.isNotBlank()
    }

    private fun scheduleMetricRefresh() {
        if (metricRefreshScheduled || destroyed) return
        metricRefreshScheduled = true
        mainHandler.postDelayed(metricRefresh, METRIC_REFRESH_INTERVAL_MS)
    }

    private fun cancelMetricRefresh() {
        metricRefreshScheduled = false
        mainHandler.removeCallbacks(metricRefresh)
    }

    companion object {
        private const val LOG_TAG = "GlassMediaStream"
        private const val METRIC_REFRESH_INTERVAL_MS = 500L
        private const val WAV_HEADER_BYTES = 44L

        private fun boundedIoExecutor(name: String, capacity: Int): ThreadPoolExecutor =
            ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                ArrayBlockingQueue(capacity),
                { task -> Thread(task, name) },
                ThreadPoolExecutor.AbortPolicy(),
            )
    }
}
