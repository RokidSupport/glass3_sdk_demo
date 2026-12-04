package com.rokid.glass.mediastream.transport.webrtc.video

import livekit.org.webrtc.EglBase
import livekit.org.webrtc.HardwareVideoEncoderFactory
import livekit.org.webrtc.MediaStreamTrack
import livekit.org.webrtc.RtpCapabilities
import livekit.org.webrtc.SoftwareVideoEncoderFactory
import livekit.org.webrtc.VideoCodecInfo
import livekit.org.webrtc.VideoEncoder
import livekit.org.webrtc.VideoEncoderFactory
import livekit.org.webrtc.VideoEncoderFallback

/**
 * 优先硬件 H.264 的编码器工厂。
 *
 * WebRTC 自带的 [livekit.org.webrtc.DefaultVideoEncoderFactory] 会把软件编码器放在前面，
 * 并通过 VideoEncoderFallback 回退到硬件，实际经常落到软件 VP8。这里改成：
 *
 * 1. H.264 编码器排在 VP8/VP9 前面，并优先使用硬件 H.264；
 * 2. 硬件不可用或初始化失败时回退到软件编码器；
 * 3. 通过 [codecCapabilities] 把 H.264 放到 SDP 协商的首选位置。
 */
internal class HardwareFirstVideoEncoderFactory(
    eglContext: EglBase.Context,
    enableIntelVp8Encoder: Boolean = true,
    enableH264HighProfile: Boolean = true,
) : VideoEncoderFactory {
    private val hardware = HardwareVideoEncoderFactory(
        eglContext,
        enableIntelVp8Encoder,
        enableH264HighProfile,
    )
    private val software = SoftwareVideoEncoderFactory()

    private val orderedCodecs: Array<VideoCodecInfo> = preferH264(
        hardware.getSupportedCodecs().toList() + software.getSupportedCodecs().toList(),
    ).distinctBy { it.codecKey() }.toTypedArray()

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
        val hardwareEncoder = hardware.createEncoder(info)
        val softwareEncoder = software.createEncoder(info)
        return when {
            hardwareEncoder != null && softwareEncoder != null ->
                VideoEncoderFallback(hardwareEncoder, softwareEncoder)
            hardwareEncoder != null -> hardwareEncoder
            else -> softwareEncoder
        }
    }

    override fun getSupportedCodecs(): Array<VideoCodecInfo> = orderedCodecs

    /**
     * 供 RtpTransceiver.setCodecPreferences 使用，H.264 在前。
     * 失败不影响编码器工厂本身的 H.264 优先级。
     */
    fun codecCapabilities(): List<RtpCapabilities.CodecCapability> =
        orderedCodecs.map { codec ->
            RtpCapabilities.CodecCapability().apply {
                name = codec.name
                kind = MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO
                clockRate = VIDEO_CLOCK_RATE
                parameters = codec.params ?: emptyMap()
            }
        }

    private companion object {
        const val VIDEO_CLOCK_RATE = 90_000
    }
}

/**
 * 稳定排序：H.264 在前，其余保持原有顺序。
 * 单独抽出来便于在 JVM 单测里验证编码器顺序。
 */
internal fun preferH264(codecs: List<VideoCodecInfo>): List<VideoCodecInfo> =
    codecs.sortedWith(compareBy { if (it.isH264()) 0 else 1 })

private fun VideoCodecInfo.isH264(): Boolean = name.equals("H264", ignoreCase = true)

private fun VideoCodecInfo.codecKey(): String =
    "${name.uppercase()}:${(params ?: emptyMap()).toSortedMap()}"
