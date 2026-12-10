package com.rokid.glass.mediastream.sender.streaming

import com.rokid.glass.mediastream.sender.pairing.ReceiverEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReceiverEndpointTest {
    @Test
    fun preserves_signaling_url_and_extracts_the_receiver_for_confirmation() {
        val endpoints = mapOf(
            "ws://192.168.3.91:8080/ws" to "192.168.3.91:8080",
            "wss://receiver.example.com/ws" to "receiver.example.com",
            "ws://[fd00::2]:8080/ws" to "[fd00::2]:8080",
        )

        endpoints.forEach { (url, authority) ->
            val endpoint = ReceiverEndpoint.parse("  $url  ")
            assertEquals(url, endpoint?.url)
            assertEquals(authority, endpoint?.authority)
        }
    }

    @Test
    fun rejects_unusable_or_unrelated_qr_payloads() {
        listOf(
            null, "", "https://example.com", "ws://localhost:8080/ws", "ws://127.0.0.2/ws",
            "ws://[::1]/ws", "ws://0.0.0.0/ws", "ws://host:0/ws", "ws://host:65536/ws",
            "ws://name@host/ws", "ws://host/ws#fragment", "ws://host/ws?q=" + "a".repeat(512),
        ).forEach { assertNull(ReceiverEndpoint.parse(it)) }
    }
}
