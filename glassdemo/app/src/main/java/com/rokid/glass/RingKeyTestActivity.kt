package com.rokid.glass

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.rokid.glass.base.BaseGlassActivity
import com.rokid.glass.base.GlassKeyEvent
import com.rokid.glesse.R
import com.rokid.glesse.databinding.ActivityRingKeyTestBinding

/**
 * 指环按键验证页。
 *
 * 在页面中查看原始 Android KeyEvent，以及 BaseGlassActivity 将其转换为
 * FRONT / BEHIND / CLICK 的结果。页面主动消费这三个手势，验证第三方应用可以自定义按键。
 */
class RingKeyTestActivity : BaseGlassActivity() {
    private companion object {
        const val TAG = "RingKeyTestActivity"
        const val DOUBLE_CLICK_TIMEOUT_MS = 500L
        const val LONG_PRESS_TIMEOUT_MS = 500L
        const val F1_DOUBLE_CLICK_WINDOW_MS = 500L
    }

    override val translateTouchToGlassGesture = false
    private lateinit var binding: ActivityRingKeyTestBinding
    private val actionHandler = Handler(Looper.getMainLooper())
    private var pendingSingleClick: Runnable? = null
    private var pendingLongPress: Runnable? = null
    private var lastF1DownAt = 0L
    private var recentF1Count = 0
    private var consumedRingDoubleBackUp = false

    // 息屏时 RGR01 单击的 F1 会先被 WindowManager 当作唤醒键消费，不会进入 Activity。
    // 因此只能在屏幕亮起后通过系统广播补记这个“单击亮屏”事件。
    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON) {
                Log.i(TAG, "SCREEN_ON while activity alive")
                showCustomAction(getString(R.string.ring_key_test_screen_on))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRingKeyTestBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val screenOnFilter = IntentFilter(Intent.ACTION_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenOnReceiver, screenOnFilter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenOnReceiver, screenOnFilter)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val raw = "action=${actionName(event.action)} " +
            "key=${KeyEvent.keyCodeToString(event.keyCode)} (${event.keyCode}) " +
            "repeat=${event.repeatCount} " +
            "device=${event.device?.name.orEmpty()} source=${event.source}"
        Log.i(TAG, "RAW $raw")
        binding.tvRingRawValue.text = raw

        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_F1) {
                rememberF1Press()
            } else {
                val wasRapidF1 = recentF1Count >= 2
                recentF1Count = 0
                cancelPendingLongPress()

                // RGR01 中间键双击的原始序列是 F1 → F1 → BACK。
                // 只拦截“F1 后紧跟 BACK”的指环双击，普通返回键仍可退出页面。
                if (event.keyCode == KeyEvent.KEYCODE_BACK && wasRapidF1) {
                    cancelPendingSingleClick()
                    showCustomAction(getString(R.string.ring_key_test_middle_double_click))
                    consumedRingDoubleBackUp = true
                    return true
                }
            }
        }

        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            event.action == KeyEvent.ACTION_UP &&
            consumedRingDoubleBackUp
        ) {
            consumedRingDoubleBackUp = false
            return true
        }

        // 中间键用原始 KeyEvent 自己识别双击。GlassKeyInput 对 100ms 内的同名手势会去重，
        // 快速双击的第二次 CLICK 会被丢掉，所以这里不让它先经过 GlassKeyInput。
        if (event.keyCode == KeyEvent.KEYCODE_ENTER ||
            event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                binding.tvRingConvertedValue.text = "CLICK (100003)"
                if (event.repeatCount == 0) handleMiddleClick()
            }
            return true
        }

        // RGR01 普通按键会先发送 F1，约 300ms 后才是 ENTER/方向键。
        // F1 后 500ms 内没有后续按键时才视为长按；F2 作为其他键显示。
        if (event.keyCode == KeyEvent.KEYCODE_F1 || event.keyCode == KeyEvent.KEYCODE_F2) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val keyName = KeyEvent.keyCodeToString(event.keyCode)
                binding.tvRingConvertedValue.text =
                    getString(R.string.ring_key_test_not_base, keyName)
                if (event.keyCode == KeyEvent.KEYCODE_F1) {
                    scheduleMiddleLongPress()
                } else {
                    showCustomAction(getString(R.string.ring_key_test_key_f2))
                }
            }
            return true
        }

        return super.dispatchKeyEvent(event)
    }

    override fun onGlassKeyEvent(keyEvent: Int): Boolean {
        val gesture = when (keyEvent) {
            GlassKeyEvent.KEYCODE_FRONT -> "FRONT"
            GlassKeyEvent.KEYCODE_BEHIND -> "BEHIND"
            GlassKeyEvent.KEYCODE_CLICK -> "CLICK"
            else -> return super.onGlassKeyEvent(keyEvent)
        }
        Log.i(TAG, "BASE gesture=$gesture ($keyEvent), consumed=true")
        binding.tvRingConvertedValue.text = "$gesture ($keyEvent)"

        when (keyEvent) {
            GlassKeyEvent.KEYCODE_FRONT ->
                showCustomAction(getString(R.string.ring_key_test_right_click))
            GlassKeyEvent.KEYCODE_BEHIND ->
                showCustomAction(getString(R.string.ring_key_test_left_click))
            // 正常情况下上面的原始 KEYCODE_ENTER 分支已经截获，不会到这里。
            GlassKeyEvent.KEYCODE_CLICK -> handleMiddleClick()
        }
        return true
    }

    private fun handleMiddleClick() {
        val pending = pendingSingleClick
        if (pending != null) {
            actionHandler.removeCallbacks(pending)
            pendingSingleClick = null
            showCustomAction(getString(R.string.ring_key_test_middle_double_click))
            return
        }

        val singleClick = Runnable {
            pendingSingleClick = null
            showCustomAction(getString(R.string.ring_key_test_middle_click))
        }
        pendingSingleClick = singleClick
        actionHandler.postDelayed(singleClick, DOUBLE_CLICK_TIMEOUT_MS)
    }

    private fun scheduleMiddleLongPress() {
        cancelPendingLongPress()
        val longPress = Runnable {
            pendingLongPress = null
            showCustomAction(getString(R.string.ring_key_test_middle_long_press))
        }
        pendingLongPress = longPress
        actionHandler.postDelayed(longPress, LONG_PRESS_TIMEOUT_MS)
    }

    private fun cancelPendingLongPress() {
        pendingLongPress?.let { actionHandler.removeCallbacks(it) }
        pendingLongPress = null
    }

    private fun rememberF1Press() {
        val now = SystemClock.uptimeMillis()
        recentF1Count =
            if (now - lastF1DownAt <= F1_DOUBLE_CLICK_WINDOW_MS) recentF1Count + 1 else 1
        lastF1DownAt = now
    }

    private fun cancelPendingSingleClick() {
        pendingSingleClick?.let { actionHandler.removeCallbacks(it) }
        pendingSingleClick = null
    }

    private fun showCustomAction(action: String) {
        Log.i(TAG, "CUSTOM action=$action, consumed=true")
        binding.tvRingActionValue.text =
            getString(R.string.ring_key_test_custom_action, action)
    }

    override fun onDestroy() {
        cancelPendingSingleClick()
        cancelPendingLongPress()
        unregisterReceiver(screenOnReceiver)
        super.onDestroy()
    }

    private fun actionName(action: Int): String = when (action) {
        KeyEvent.ACTION_DOWN -> "ACTION_DOWN"
        KeyEvent.ACTION_UP -> "ACTION_UP"
        KeyEvent.ACTION_MULTIPLE -> "ACTION_MULTIPLE"
        else -> action.toString()
    }
}
