package com.rokid.glass.mediastream.sender.streaming

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import com.rokid.glass.mediastream.capture.MediaErrorCode
import com.rokid.glass.mediastream.capture.MediaFailureCatalog
import com.rokid.glass.mediastream.sender.R
import com.rokid.glass.mediastream.streaming.GlassMediaStreamer
import com.rokid.glass.mediastream.streaming.StreamingOptions
import com.rokid.glass.mediastream.streaming.StreamingState
import com.rokid.glass.mediastream.streaming.StreamingStatus

/** Owns a single user-started stream in the app process, independently of the Activity. */
class StreamingService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var streamer: GlassMediaStreamer? = null
    private var sessionId: Int? = null
    private var finishing = false
    private var receiverSaved = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requestedId = intent?.getIntExtra(EXTRA_SESSION, 0) ?: 0
        val snapshot = StreamingSessionState.snapshot
        val options = snapshot.options
        when {
            intent?.action == ACTION_START && sessionId == null &&
                requestedId == currentSessionId && options != null -> startSession(requestedId, options)
            intent?.action == ACTION_STOP && requestedId == sessionId -> endSession()
            sessionId == null -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startSession(id: Int, options: StreamingOptions) {
        sessionId = id
        finishing = false
        receiverSaved = false
        try {
            var types = 0
            if (options.videoEnabled) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (options.audioEnabled) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(NOTIFICATION_ID, notification(id), types)
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "${packageName}:Streaming").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            val active = GlassMediaStreamer.create(applicationContext)
            streamer = active
            active.start(options) {
                if (!finishing && streamer === active) updateStatus(active.currentStatus(), options)
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Unable to start streaming service", error)
            val failure = MediaFailureCatalog.forCode(MediaErrorCode.PERMISSION_REQUIRED).copy(
                userMessage = getString(R.string.streaming_service_start_failed),
                suggestedAction = getString(R.string.streaming_service_retry),
            )
            endSession(StreamingStatus(StreamingState.ERROR, failure = failure))
        }
    }

    private fun updateStatus(status: StreamingStatus, options: StreamingOptions) {
        if ((status.state == StreamingState.ERROR && !status.retryScheduled) ||
            status.failure?.code == MediaErrorCode.RECEIVER_NOT_READY
        ) {
            endSession(status.copy(
                state = StreamingState.ERROR,
                failure = status.failure?.copy(cause = null),
            ))
            return
        }
        if (status.state == StreamingState.STREAMING && !receiverSaved) {
            receiverSaved = true
            getSharedPreferences(STREAMING_SETTINGS, MODE_PRIVATE)
                .edit().putString(KEY_SUCCESSFUL_SERVER_URL, options.serverUrl).apply()
        }
        StreamingSessionState.update(StreamingSessionSnapshot(options, status))
    }

    private fun endSession(terminal: StreamingStatus = StreamingStatus(StreamingState.IDLE)) {
        if (finishing) return
        finishing = true
        StreamingSessionState.update(StreamingSessionState.snapshot.copy(status = StreamingStatus(StreamingState.STOPPING)))
        streamer?.release()
        finishAfterCleanup(terminal, SystemClock.elapsedRealtime() + CLEANUP_TIMEOUT_MS)
    }

    private fun finishAfterCleanup(terminal: StreamingStatus, deadlineMs: Long) {
        if (streamer?.isReleaseComplete() == false) {
            if (SystemClock.elapsedRealtime() < deadlineMs) {
                handler.postDelayed({ finishAfterCleanup(terminal, deadlineMs) }, 100)
                return
            }
            Log.w(TAG, "Timed out waiting for media cleanup")
        }
        streamer = null
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        clearSession(terminal)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        endSession()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        finishing = true
        handler.removeCallbacksAndMessages(null)
        streamer?.release()
        streamer = null
        releaseWakeLock()
        clearSession(StreamingStatus(StreamingState.IDLE))
        super.onDestroy()
    }

    private fun clearSession(status: StreamingStatus) {
        if (sessionId == null || sessionId != currentSessionId) return
        sessionId = null
        currentSessionId = null
        StreamingSessionState.update(StreamingSessionSnapshot(status = status))
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    private fun notification(id: Int): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL_ID, getString(R.string.streaming_notification_title), NotificationManager.IMPORTANCE_LOW,
        ))
        val openPage = PendingIntent.getActivity(
            this, 0,
            Intent(this, StreamingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, id, command(this, ACTION_STOP, id), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle(getString(R.string.streaming_notification_title))
            .setContentText(getString(R.string.streaming_notification_text))
            .setContentIntent(openPage)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop_stream), stop).build())
            .build()
    }

    internal companion object {
        const val STREAMING_SETTINGS = "media_streaming_settings"
        const val KEY_SUCCESSFUL_SERVER_URL = "successful_server_url"
        private const val TAG = "GlassStreamingService"
        private const val CHANNEL_ID = "media_streaming"
        private const val NOTIFICATION_ID = 10
        private const val CLEANUP_TIMEOUT_MS = 10_000L
        private const val ACTION_START = "glass.media.START_STREAM"
        private const val ACTION_STOP = "glass.media.STOP_STREAM"
        private const val EXTRA_SESSION = "stream_session_id"
        private var nextSessionId = 0
        private var currentSessionId: Int? = null

        @MainThread
        fun start(context: Context, options: StreamingOptions) {
            if (currentSessionId != null) return
            val id = ++nextSessionId
            currentSessionId = id
            try {
                ContextCompat.startForegroundService(context, command(context, ACTION_START, id))
            } catch (error: RuntimeException) {
                currentSessionId = null
                throw error
            }
            StreamingSessionState.update(StreamingSessionSnapshot(options, StreamingStatus(StreamingState.PREPARING)))
        }

        @MainThread
        fun stop(context: Context) {
            val id = currentSessionId ?: return
            context.startService(command(context, ACTION_STOP, id))
        }

        private fun command(context: Context, action: String, id: Int) =
            Intent(context, StreamingService::class.java).setAction(action).putExtra(EXTRA_SESSION, id)
    }
}
