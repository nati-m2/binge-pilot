package android.view

import android.os.Handler
import android.os.Looper
import com.sun.jna.Function
import java.awt.GraphicsEnvironment

open class View {
    private val handler = Handler(Looper.getMainLooper())
    fun post(block: () -> Unit) = handler.post(block)
    fun postDelayed(block: () -> Unit, ms: Long) = handler.postDelayed(block, ms)
    companion object { const val LAYOUT_DIRECTION_LTR = 0; const val LAYOUT_DIRECTION_RTL = 1 }
}

class Window {
    val decorView = View()
    private var awake = false
    fun addFlags(flags: Int) { if (flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0) { awake = true; stayAwake(true) } }
    internal fun close() { if (awake) stayAwake(false) }

    /** ES_CONTINUOUS, with ES_SYSTEM_REQUIRED and ES_DISPLAY_REQUIRED while a film plays. */
    private fun stayAwake(on: Boolean) { runCatching {
        Function.getFunction("kernel32", "SetThreadExecutionState").invokeInt(arrayOf(if (on) 0x80000003.toInt() else 0x80000000.toInt()))
    } }
}

object WindowManager { object LayoutParams { const val FLAG_KEEP_SCREEN_ON = 0x80 } }

class KeyEvent(val action: Int, val keyCode: Int, val repeatCount: Int = 0) {
    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val KEYCODE_BACK = 4
        const val KEYCODE_DPAD_UP = 19
        const val KEYCODE_DPAD_DOWN = 20
        const val KEYCODE_DPAD_LEFT = 21
        const val KEYCODE_DPAD_RIGHT = 22
        const val KEYCODE_DPAD_CENTER = 23
        const val KEYCODE_ENTER = 66
        const val KEYCODE_MENU = 82
        const val KEYCODE_MEDIA_PLAY_PAUSE = 85
        const val KEYCODE_MEDIA_NEXT = 87
        const val KEYCODE_MEDIA_PREVIOUS = 88
        const val KEYCODE_MEDIA_REWIND = 89
        const val KEYCODE_MEDIA_FAST_FORWARD = 90
        const val KEYCODE_MEDIA_PLAY = 126
        const val KEYCODE_MEDIA_PAUSE = 127
        const val KEYCODE_NUMPAD_ENTER = 160
        const val KEYCODE_INFO = 165
    }
}

/** The monitor. Java can't ask Windows about HDR, so no types are listed. */
class Display(val mode: Mode) {
    class Mode(val physicalWidth: Int, val physicalHeight: Int, val refreshRate: Float)
    class HdrCapabilities(val supportedHdrTypes: IntArray) {
        companion object {
            const val HDR_TYPE_DOLBY_VISION = 1
            const val HDR_TYPE_HDR10 = 2
            const val HDR_TYPE_HLG = 3
            const val HDR_TYPE_HDR10_PLUS = 4
        }
    }
    val hdrCapabilities: HdrCapabilities? = null

    companion object {
        fun current(): Display? = runCatching {
            val m = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.displayMode
            Display(Mode(m.width, m.height, m.refreshRate.toFloat()))
        }.getOrNull()
    }
}
