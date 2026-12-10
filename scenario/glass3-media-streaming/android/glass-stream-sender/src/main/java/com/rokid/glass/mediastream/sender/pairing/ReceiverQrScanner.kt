package com.rokid.glass.mediastream.sender.pairing

import android.view.ViewGroup
import com.google.mlkit.vision.barcode.common.Barcode
import com.rokid.glass.mediastream.sender.R
import com.rokid.glass.mediastream.sender.databinding.PanelReceiverScanBinding
import com.rokid.security.glass3.qrcode.api.GlassScanCallback

/** Owns the SDK camera view only while the pairing panel is open. Call on the UI thread. */
internal class ReceiverQrScanner(
    private val binding: PanelReceiverScanBinding,
    private val onIdentified: (ReceiverEndpoint) -> Unit,
    private val onFailure: (String) -> Unit,
) : AutoCloseable {
    private var open = true

    fun start() {
        binding.scannerView.hideViewfinder()
        binding.scannerView.post {
            if (!open) return@post
            try {
                binding.scannerView.startScan(
                    callback = object : GlassScanCallback {
                        override fun onScanSuccess(content: String?, barcode: Barcode) {
                            if (!open) return
                            val endpoint = ReceiverEndpoint.parse(content)
                            if (endpoint == null) {
                                binding.scanHint.setText(R.string.scan_invalid_code)
                            } else {
                                close()
                                onIdentified(endpoint)
                            }
                        }

                        override fun onScanFailure(error: String) = fail(error)
                    },
                    stopOnSuccess = false,
                    cameraZoomLevel = 5,
                )
            } catch (error: RuntimeException) {
                fail(error.message ?: error.javaClass.simpleName)
            }
        }
    }

    private fun fail(error: String) {
        if (!open) return
        close()
        onFailure(error)
    }

    override fun close() {
        if (!open) return
        open = false
        // Detaching the SDK view releases the camera and QR decoder.
        (binding.root.parent as? ViewGroup)?.removeView(binding.root)
    }
}
