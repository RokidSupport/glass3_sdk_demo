package com.rokid.glass.mediastream.transport.webrtc.audio

import android.media.AudioFormat
import com.rokid.glass.mediastream.capture.AudioFrameListener
import com.rokid.glass.mediastream.capture.PcmFrame
import java.nio.ByteBuffer
import java.util.concurrent.locks.LockSupport
import livekit.org.webrtc.audio.JavaAudioDeviceModule.AudioBufferCallback

internal fun interface NanoClock {
    fun nowNs(): Long
}

internal class WebRtcAudioAdapter(
    private val ringBuffer: PcmRingBuffer,
    private val clock: NanoClock = NanoClock(System::nanoTime),
    private val parkNanos: (Long) -> Unit = LockSupport::parkNanos,
) : AudioBufferCallback, AudioFrameListener, AutoCloseable {
    // Only the WebRTC external recording thread reads or updates this deadline.
    private var nextFrameAtNs: Long? = null

    override fun onAudioFrame(frame: PcmFrame) {
        require(frame.sampleRateHz == SAMPLE_RATE_HZ) { "Glass PCM must use 16 kHz" }
        require(frame.channelCount == CHANNEL_COUNT) { "Glass PCM must be mono" }
        require(frame.bitsPerSample == BITS_PER_SAMPLE) { "Glass PCM must use two-byte PCM16 samples" }
        ringBuffer.write(frame)
    }

    override fun onBuffer(
        buffer: ByteBuffer,
        audioFormat: Int,
        channelCount: Int,
        sampleRate: Int,
        bytesRead: Int,
        captureTimeNs: Long,
    ): Long {
        require(audioFormat == AudioFormat.ENCODING_PCM_16BIT) { "WebRTC audio must be PCM16" }
        require(channelCount == CHANNEL_COUNT) { "WebRTC audio must be mono" }
        require(sampleRate == SAMPLE_RATE_HZ) { "WebRTC audio must use 16 kHz" }

        buffer.clear()
        val frameDurationNs = buffer.capacity().toLong() * NANOS_PER_SECOND / BYTES_PER_SECOND
        if (awaitFrameSlot(frameDurationNs)) {
            ringBuffer.trimTo(STARTUP_BUFFER_BYTES)
        }
        val result = ringBuffer.readInto(
            target = buffer,
            requestedBytes = buffer.capacity(),
            fallbackTimeNs = clock.nowNs(),
        )
        buffer.position(0)
        return result.captureTimeNs
    }

    // With Android AudioRecord disabled, WebRTC calls this callback in a loop.
    // Keep the 10 ms PCM blocks on a monotonic schedule even when several are already queued.
    private fun awaitFrameSlot(frameDurationNs: Long): Boolean {
        val now = clock.nowNs()
        val next = nextFrameAtNs
        val scheduled = next ?: (now + STARTUP_BUFFER_MS * NANOS_PER_MILLISECOND)
        // Rebase after a missed slot so a stalled thread cannot send a burst to catch up.
        val deadline = if (now - scheduled >= frameDurationNs) now else scheduled
        var remaining = deadline - now
        while (remaining > 0 && !Thread.currentThread().isInterrupted) {
            parkNanos(remaining)
            remaining = deadline - clock.nowNs()
        }
        nextFrameAtNs = deadline + frameDurationNs
        return next == null
    }

    override fun close() {
        ringBuffer.close()
    }

    internal fun metrics(): PcmBufferMetrics = ringBuffer.metrics()

    private companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val CHANNEL_COUNT = 1
        const val BITS_PER_SAMPLE = 16
        const val BYTES_PER_SECOND = 32_000
        const val STARTUP_BUFFER_MS = 40L
        const val STARTUP_BUFFER_BYTES = 1_280
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val NANOS_PER_SECOND = 1_000_000_000L
    }
}
