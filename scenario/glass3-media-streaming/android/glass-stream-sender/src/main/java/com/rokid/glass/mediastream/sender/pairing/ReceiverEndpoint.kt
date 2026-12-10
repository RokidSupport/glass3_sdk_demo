package com.rokid.glass.mediastream.sender.pairing

import java.net.URI
import java.util.Locale

/** The receiver QR contains the complete WebSocket URL used by the existing signaling client. */
internal class ReceiverEndpoint private constructor(val url: String, val authority: String) {
    companion object {
        fun parse(payload: String?): ReceiverEndpoint? {
            val url = payload?.trim()?.takeIf { it.length in 1..512 } ?: return null
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
            if (uri.scheme !in listOf("ws", "wss") || uri.userInfo != null || uri.fragment != null) {
                return null
            }
            if (uri.port != -1 && uri.port !in 1..65_535) return null
            if (host == "localhost" || host.endsWith(".localhost") || host == "0.0.0.0" ||
                host == "[::1]" || host == "[::]" || host.matches(Regex("127(\\.\\d{1,3}){3}"))
            ) return null
            return ReceiverEndpoint(url, uri.rawAuthority)
        }
    }
}
