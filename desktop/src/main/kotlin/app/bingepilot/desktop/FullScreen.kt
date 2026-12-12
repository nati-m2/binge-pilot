package app.bingepilot.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import java.awt.Frame

/**
 * Full screen as a window with no frame over the whole monitor. Not Compose's own (WindowPlacement.Fullscreen): that
 * is Java's exclusive mode, which minimizes the window whenever it loses the focus (closing the player did that),
 * ends when another of our windows opens, and comes back in the wrong size on a scaled display.
 */
class FullScreen {
    var on by mutableStateOf(false); private set
    private val frame = WinUser.WS_OVERLAPPEDWINDOW or WinUser.WS_MAXIMIZE
    /** Where the window was before it was [maximized], if it was. */
    private var before: WinUser.WINDOWPLACEMENT? = null
    private var maximized = false

    fun toggle(window: Frame) {
        val u = User32.INSTANCE
        val h = WinDef.HWND(Native.getComponentPointer(window))
        val flags = WinUser.SWP_NOZORDER or WinUser.SWP_NOOWNERZORDER or WinUser.SWP_FRAMECHANGED
        if (!on) {
            maximized = window.extendedState == Frame.MAXIMIZED_BOTH
            before = WinUser.WINDOWPLACEMENT().also { u.GetWindowPlacement(h, it); it.showCmd = WinUser.SW_SHOWNORMAL }
            val monitor = WinUser.MONITORINFO().also { u.GetMonitorInfo(u.MonitorFromWindow(h, WinUser.MONITOR_DEFAULTTONEAREST), it) }.rcMonitor
            on = true
            // Only the frame: the style also says whether the window takes input, and an old answer would lock it
            u.SetWindowLong(h, WinUser.GWL_STYLE, u.GetWindowLong(h, WinUser.GWL_STYLE) and frame.inv())
            u.SetWindowPos(h, null, monitor.left, monitor.top, monitor.right - monitor.left, monitor.bottom - monitor.top, flags)
        } else {
            on = false
            u.SetWindowLong(h, WinUser.GWL_STYLE, u.GetWindowLong(h, WinUser.GWL_STYLE) or WinUser.WS_OVERLAPPEDWINDOW)
            before?.let { u.SetWindowPlacement(h, it) }
            u.SetWindowPos(h, null, 0, 0, 0, 0, flags or WinUser.SWP_NOMOVE or WinUser.SWP_NOSIZE)
            if (maximized) window.extendedState = Frame.MAXIMIZED_BOTH
        }
    }
}
