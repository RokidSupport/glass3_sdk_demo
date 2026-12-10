package com.rokid.glass.mediastream.sender.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.rokid.security.glass3.open.sdk.GlassSdk
import com.rokid.security.glass3.open.sdk.client.IServiceConnectionCallback
import com.rokid.security.glass3.sdk.base.data.offlineCmd.bean.VoiceAction
import com.rokid.security.glass3.sdk.base.data.offlineCmd.listener.IVoiceCallback
import com.rokid.security.system.server.offlineCmd.IOfflineCmdService

/** Registers commands with the system recognizer. The app never opens a mic for voice control. */
internal class GlassVoiceCommands(
    context: Context,
    private val onAvailabilityChanged: () -> Unit,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val appContext = context.applicationContext
    private var actions = emptyList<VoiceAction>()
    private var service: IOfflineCmdService? = null
    private var foreground = false
    private var generation = 0
    private var ownsBinding = false
    private var closed = false

    val available: Boolean get() = service != null

    fun bind() {
        if (GlassSdk.isReady()) return
        ownsBinding = true
        GlassSdk.bindSecurityService(appContext, object : IServiceConnectionCallback {
            override fun onServiceConnected() {
                main.post {
                    if (closed) unbindIfOwned() else register()
                }
            }

            override fun onServiceDisconnected() {
                main.post { unregister() }
            }

            override fun onBindingDied() {
                main.post { unregister() }
            }
        })
    }

    data class Command(val words: String, val pinyin: String, val action: () -> Unit)

    fun resume(commands: List<Command>) {
        foreground = true
        val registration = ++generation
        actions = commands.map { command ->
            VoiceAction(command.words, command.pinyin, object : IVoiceCallback.Stub() {
                override fun onVoiceTriggered() {
                    main.post {
                        if (foreground && available && registration == generation && !closed) command.action()
                    }
                }
            })
        }
        register()
    }

    fun pause() {
        foreground = false
        generation++
        unregister()
        actions = emptyList()
    }

    private fun register() {
        if (!foreground || available || actions.isEmpty() || closed || !GlassSdk.isReady()) return
        val commands = GlassSdk.getGlassOfflineCmdService() ?: return
        runCatching { commands.addAll(actions) }
            .onSuccess {
                service = commands
                onAvailabilityChanged()
            }
            .onFailure { Log.w(TAG, "Could not register offline commands", it) }
    }

    private fun unregister() {
        val commands = service ?: return
        service = null
        actions.forEach { action ->
            runCatching { commands.remove(action) }
                .onFailure { Log.w(TAG, "Could not remove offline command", it) }
        }
        if (!closed) onAvailabilityChanged()
    }

    override fun close() {
        closed = true
        pause()
        unbindIfOwned()
    }

    private fun unbindIfOwned() {
        if (!ownsBinding || !GlassSdk.isReady()) return
        ownsBinding = false
        GlassSdk.unbindSecurityService()
    }

    private companion object {
        const val TAG = "GlassStreamVoice"
    }
}
