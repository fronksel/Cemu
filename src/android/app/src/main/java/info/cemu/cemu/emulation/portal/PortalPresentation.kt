package info.cemu.cemu.emulation.portal

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import java.io.File

/**
 * Shows the portal over the whole second screen, or as a small button in its corner while the GamePad's picture,
 * which lies under this window, is in use.
 */
class PortalPresentation(
    context: Context,
    display: Display,
    private val dataRoot: File,
    private var isCollapsed: Boolean,
    private val onCollapsedChange: (Boolean) -> Unit,
) : Presentation(context, display) {
    private var icons: PortalIcons? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        )
        window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        showContent()
    }

    fun setCollapsed(collapsed: Boolean) {
        if (isCollapsed == collapsed) return
        isCollapsed = collapsed
        showContent()
    }

    private fun showContent() {
        icons?.close()
        icons = null
        if (isCollapsed) {
            val size = (SMALL_SIZE_DP * resources.displayMetrics.density).toInt()
            setContentView(OpenButton(context) { onCollapsedChange(false) })
            window?.setLayout(size, size)
            window?.setGravity(Gravity.BOTTOM or Gravity.START)
            return
        }
        lateinit var view: PortalView
        val pictures = PortalIcons(File(dataRoot, "portalIcons")) { view.iconsChanged() }
        view = PortalView(
            context = context,
            backend = NativePortalBackend,
            preferences = PortalPreferences(context),
            icons = pictures,
            onShowGamePad = { onCollapsedChange(true) },
        )
        icons = pictures
        setContentView(FrameLayout(context).apply {
            addView(PortalStageView(context, view))
            addView(view)
        })
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window?.setGravity(Gravity.FILL)
    }

    override fun onStop() {
        super.onStop()
        icons?.close()
        icons = null
    }

    @SuppressLint("ViewConstructor")
    private class OpenButton(context: Context, onOpen: () -> Unit) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            contentDescription = "Skylanders portal"
            setOnClickListener { onOpen() }
        }

        override fun onDraw(canvas: Canvas) {
            val x = width / 2f
            val y = height / 2f
            val radius = minOf(x, y) * 0.8f
            paint.color = 0xE6414F5A.toInt()
            canvas.drawCircle(x, y, radius, paint)
            paint.color = 0xE698AAB3.toInt()
            canvas.drawCircle(x, y, radius * 0.8f, paint)
            paint.color = 0xFFF7FAFF.toInt()
            canvas.drawCircle(x, y, radius * 0.66f, paint)
            paint.color = 0xFFCFDCF0.toInt()
            canvas.drawCircle(x, y, radius * 0.4f, paint)
            paint.color = 0xFFF7FAFF.toInt()
            canvas.drawCircle(x, y, radius * 0.22f, paint)
        }
    }

    private companion object {
        const val SMALL_SIZE_DP = 56
    }
}
