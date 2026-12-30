package info.cemu.cemu.common.android.display

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display

object DisplayUtils {
    /** The hidden Display.TYPE_INTERNAL. */
    private const val TYPE_INTERNAL = 1

    private var launchDisplayId: Int? = null

    fun init(activity: Activity) {
        if (launchDisplayId != null) {
            return
        }
        val displayId = activity.display?.displayId ?: Display.DEFAULT_DISPLAY
        launchDisplayId = displayId
    }

    fun getInternalDisplay(context: Context): Display? {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        return displayManager.getDisplay(Display.DEFAULT_DISPLAY)
    }

    /**
     * The display for the GamePad and the portal, next to the one that [activity] is on.
     * A second built-in screen always goes before a connected monitor or TV.
     */
    fun getSecondDisplay(activity: Activity): Display? {
        val currentDisplay = activity.display
        if (currentDisplay.displayId == Display.DEFAULT_DISPLAY) {
            return getExternalDisplay(activity)
        }
        if (!currentDisplay.isBuiltIn()) {
            // The game itself is on the monitor, so both built-in screens are free.
            getExternalDisplay(activity)?.takeIf { it.isBuiltIn() }?.let { return it }
        }
        return getInternalDisplay(activity)
    }

    private fun getExternalDisplay(context: Context): Display? {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val internalDisplay = getInternalDisplay(context)
        val internalId = internalDisplay?.displayId ?: launchDisplayId
        val candidates = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .filter { display ->
                display.displayId != internalId && display.isUsableExternalDisplay(internalDisplay)
            }
        // While a built-in second screen is off, don't move over to the monitor.
        return candidates.filter { it.isBuiltIn() }
            .ifEmpty { candidates }
            .firstOrNull { it.state == Display.STATE_ON }
    }

    /** False as well when the type can't be read, which leaves the order of the system. */
    private fun Display.isBuiltIn(): Boolean = runCatching {
        // Not in the public SDK, but open to apps: it is marked @UnsupportedAppUsage without a
        // maximum target SDK.
        Display::class.java.getMethod("getType").invoke(this) == TYPE_INTERNAL
    }.getOrDefault(false)

    private fun Display.isUsableExternalDisplay(internalDisplay: Display?): Boolean {
        val hasPresentationFlag = (flags and Display.FLAG_PRESENTATION) == Display.FLAG_PRESENTATION
        val isPrivateDisplay = (flags and Display.FLAG_PRIVATE) == Display.FLAG_PRIVATE
        val hasUsableMode = mode.physicalWidth > 0 && mode.physicalHeight > 0
        val hasDifferentName = internalDisplay == null || name != internalDisplay.name
        return isValid &&
            !isPrivateDisplay &&
            hasDifferentName &&
            hasPresentationFlag &&
            hasUsableMode
    }
}
