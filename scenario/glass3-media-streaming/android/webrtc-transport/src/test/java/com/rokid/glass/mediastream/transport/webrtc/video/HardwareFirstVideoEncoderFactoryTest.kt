package com.rokid.glass.mediastream.transport.webrtc.video

import livekit.org.webrtc.VideoCodecInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class HardwareFirstVideoEncoderFactoryTest {
    @Test
    fun h264_codecs_are_ordered_before_vp8_and_vp9() {
        val codecs = listOf(
            codec("VP8"),
            codec("VP9"),
            codec("H264", mapOf("profile-level-id" to "42e01f")),
            codec("H264", mapOf("profile-level-id" to "640c1f")),
        )

        val ordered = preferH264(codecs)

        assertEquals(
            listOf("H264", "H264", "VP8", "VP9"),
            ordered.map { it.name },
        )
    }

    @Test
    fun non_h264_codec_order_is_preserved() {
        val codecs = listOf(codec("VP9"), codec("VP8"), codec("AV1"))

        assertEquals(
            listOf("VP9", "VP8", "AV1"),
            preferH264(codecs).map { it.name },
        )
    }

    private fun codec(name: String, params: Map<String, String> = emptyMap()): VideoCodecInfo =
        VideoCodecInfo(name, params, emptyList())
}
