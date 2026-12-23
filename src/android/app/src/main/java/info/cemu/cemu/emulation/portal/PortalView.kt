package info.cemu.cemu.emulation.portal

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * The portal on the second screen: figures are dragged from the collection onto the portal and off it again.
 * Everything is laid out on a 620 x 540 grid, which is half of the AYN Thor's lower screen, and scaled to fit.
 */
@SuppressLint("ViewConstructor")
class PortalView(
    context: Context,
    private val backend: PortalBackend,
    private val preferences: PortalPreferences,
    private val icons: PortalIcons,
    private val onShowGamePad: () -> Unit,
) : View(context) {
    private enum class Panel { FIGURES, ITEMS, SWAPPER }
    private enum class Menu { NONE, ELEMENT, GAME }
    private enum class Category(val label: String, val kind: PortalKind) {
        ITEMS("Items", PortalKind.ITEM),
        TRAPS("Traps", PortalKind.TRAP),
        VEHICLES("Vehicles", PortalKind.VEHICLE),
        CRYSTALS("Crystals", PortalKind.CRYSTAL),
    }

    /** [figure] is set where a drag can start, [fromSlot] where it starts on the portal. */
    private class Target(
        val bounds: RectF,
        val figure: PortalFigure? = null,
        val fromSlot: Int? = null,
        val inList: Boolean = false,
        val onTap: (() -> Unit)? = null,
    )

    private class Drag(val figure: PortalFigure, val fromSlot: Int?, var x: Float, var y: Float)

    private var figures: List<PortalFigure> = emptyList()
    private var favorites: Set<String> = preferences.favorites
    private val placed get() = PortalSession.placed

    private var panel = Panel.FIGURES
    private var menu = Menu.NONE
    private var category = Category.ITEMS
    private var element: PortalElement? = null
    private var game: PortalGame? = null
    private var onlyFavorites = false
    private var showsBottoms = false

    private val main = Handler(Looper.getMainLooper())
    private val targets = ArrayList<Target>()
    private var pressed: Target? = null
    private var drag: Drag? = null
    private var isScrolling = false
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var lastTime = 0L
    private var scroll = 0f
    private var maxScroll = 0f
    private var velocity = 0f
    private var lastFrame = 0L
    private val listBounds = RectF()

    private var viewScale = 1f
    private var offsetX = 0f
    private var offsetY = 0f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(3f, 12f), 0f)
    }
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val heavy = Typeface.create("sans-serif-black", Typeface.NORMAL)
    private val bold = Typeface.create("sans-serif", Typeface.BOLD)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shapes = HashMap<String, Path>()
    private val rim = wavyRim(168f, 5f)
    private val innerRim = wavyRim(152f, 3f)
    private val circle = Path()

    init {
        isHapticFeedbackEnabled = true
        reload()
    }

    fun reload() {
        for (slot in placed.indices) {
            if (placed[slot] != null && !backend.isOccupied(slot)) placed[slot] = null
        }
        figures = backend.figures()
        invalidate()
    }

    fun iconsChanged() = invalidate()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        main.removeCallbacks(liftOnHold)
    }

    // region Portal

    private fun put(figure: PortalFigure) {
        val slot = figure.kind.slot
        if (slot == PortalKind.TOP.slot && figure.kind != PortalKind.TOP) take(PortalKind.BOTTOM.slot)
        if (slot == PortalKind.BOTTOM.slot && placed[PortalKind.TOP.slot]?.kind != PortalKind.TOP) {
            take(PortalKind.TOP.slot)
        }
        val replaces = placed[slot] != null
        take(slot)
        placed[slot] = figure
        // A game has to notice that the old figure is gone before the new one arrives.
        val load = {
            if (placed[slot] === figure && !backend.load(figure.path, slot)) {
                placed[slot] = null
                invalidate()
            }
        }
        if (replaces) main.postDelayed(load, REPLACE_MILLIS) else load()
        invalidate()
    }

    private fun take(slot: Int) {
        if (placed[slot] == null) return
        placed[slot] = null
        backend.clear(slot)
        invalidate()
    }

    private fun choose(figure: PortalFigure) {
        if (panel == Panel.FIGURES && figure.kind == PortalKind.TOP) {
            put(figure)
            figures.firstOrNull {
                it.kind == PortalKind.BOTTOM && it.id == figure.id - 1000 && it.variant == figure.variant
            }?.let(::put)
            open(Panel.SWAPPER)
            showsBottoms = false
            return
        }
        put(figure)
    }

    private fun toggleFavorite(figure: PortalFigure) {
        favorites = if (figure.fileName in favorites) favorites - figure.fileName else favorites + figure.fileName
        preferences.favorites = favorites
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        invalidate()
    }

    private fun open(next: Panel) {
        panel = next
        menu = Menu.NONE
        resetScroll()
        invalidate()
    }

    private fun resetScroll() {
        scroll = 0f
        velocity = 0f
    }

    private inline fun change(block: () -> Unit) {
        block()
        resetScroll()
        invalidate()
    }

    private fun visibleFigures(): List<PortalFigure> = figures.filter {
        when (panel) {
            Panel.SWAPPER -> it.kind == if (showsBottoms) PortalKind.BOTTOM else PortalKind.TOP
            Panel.ITEMS -> it.kind == category.kind && passes(it)
            Panel.FIGURES -> (it.kind == PortalKind.FIGURE || it.kind == PortalKind.TOP) &&
                (element == null || it.element == element) && passes(it)
        }
    }

    private fun passes(figure: PortalFigure) =
        (game == null || figure.game == game) && (!onlyFavorites || figure.fileName in favorites)

    // endregion
    // region Drawing

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        viewScale = min(w / WIDTH, h / HEIGHT)
        offsetX = (w - WIDTH * viewScale) / 2
        offsetY = (h - HEIGHT * viewScale) / 2
    }

    override fun onDraw(canvas: Canvas) {
        targets.clear()
        canvas.drawColor(GROUND)
        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.scale(viewScale, viewScale)
        drawPortal(canvas)
        drawTopButtons(canvas)
        drawBottomButtons(canvas)
        drawPanel(canvas)
        if (menu == Menu.GAME) drawGameMenu(canvas)
        drawDrag(canvas)
        canvas.restore()
        advanceScroll()
    }

    private fun drawPortal(canvas: Canvas) {
        val main = placed[0] ?: placed[1]
        val dragged = drag?.takeIf { it.fromSlot == null }?.figure
        val glow = when {
            dragged != null -> dragged.element?.color ?: SOFT
            main != null -> main.element?.color ?: SOFT
            else -> 0xFF5F8594.toInt()
        }
        disc(canvas, CENTER_X, CENTER_Y, 206f, HALO)
        fill.color = 0xFF6D7F83.toInt()
        canvas.drawPath(rim, fill)
        fill.color = 0xFF4D5F65.toInt()
        canvas.drawPath(innerRim, fill)
        disc(canvas, CENTER_X, CENTER_Y, 140f, glow)
        disc(canvas, CENTER_X, CENTER_Y, 131f, DEEP)
        dots.color = glow
        canvas.drawCircle(CENTER_X, CENTER_Y, 118f, dots)

        val top = placed[0]
        val bottom = placed[1]
        val isSwapper = top?.kind == PortalKind.TOP || bottom != null
        if (isSwapper) {
            top?.let { drawPlaced(canvas, it, 0, CENTER_X, CENTER_Y, 82f, half = 1) }
            bottom?.let { drawPlaced(canvas, it, 1, CENTER_X, CENTER_Y, 82f, half = 2) }
            if (top == null) label(canvas, "Choose a top half", CENTER_X, CENTER_Y - 34, 17f, PALE)
            if (bottom == null) label(canvas, "Choose a bottom half", CENTER_X, CENTER_Y + 44, 17f, PALE)
        } else if (top != null) {
            drawPlaced(canvas, top, 0, CENTER_X, CENTER_Y, 90f)
        } else if (!backend.isPortalEmulated()) {
            label(canvas, "The portal is off", CENTER_X, CENTER_Y - 26, 21f, INK, heavy)
            label(canvas, "Turn on Emulate Skylander", CENTER_X, CENTER_Y + 4, 15f, PALE)
            label(canvas, "Portal in Settings, then", CENTER_X, CENTER_Y + 25, 15f, PALE)
            label(canvas, "restart the game", CENTER_X, CENTER_Y + 46, 15f, PALE)
        } else {
            val hint = if (dragged != null) "Drop here" else "Drag a figure here"
            label(canvas, hint, CENTER_X, CENTER_Y + 8, 21f, if (dragged != null) INK else FAINT, heavy)
        }
        placed[2]?.let { drawPlaced(canvas, it, 2, CENTER_X - 116, CENTER_Y + 116, 42f) }
        placed[3]?.let { drawPlaced(canvas, it, 3, CENTER_X + 116, CENTER_Y + 116, 42f) }

        val name = when {
            !isSwapper -> top?.name
            top == null || bottom == null -> null
            top.name == bottom.name -> top.name
            else -> "${top.name} + ${bottom.name}"
        } ?: return
        text.typeface = heavy
        text.textSize = 18f
        val shown = shorten(name, 300f)
        val half = text.measureText(shown) / 2 + 16
        box(canvas, CENTER_X - half, 78f, CENTER_X + half, 112f, 12f, INK)
        label(canvas, shown, CENTER_X, 101f, 18f, GROUND, heavy)
    }

    private fun drawPlaced(
        canvas: Canvas, figure: PortalFigure, slot: Int, x: Float, y: Float, radius: Float, half: Int = 0,
    ) {
        val alpha = if (drag?.fromSlot == slot) 0.3f else 1f
        val gap = if (half == 0) 0f else 2f
        val top = if (half == 2) y + gap else y - radius
        val bottom = if (half == 1) y - gap else y + radius
        canvas.save()
        canvas.clipRect(x - radius, top, x + radius, bottom)
        drawFigure(canvas, figure, x, y, radius, alpha)
        canvas.restore()
        targets += Target(RectF(x - radius, top, x + radius, bottom), figure, slot)
    }

    /** The picture of a figure in a circle, or its element's symbol with a ring when there is none. */
    private fun drawFigure(canvas: Canvas, figure: PortalFigure, x: Float, y: Float, radius: Float, alpha: Float) {
        val bitmap = icons.figure(figure)
        if (bitmap != null) {
            drawBitmap(canvas, bitmap, x, y, radius, alpha)
            return
        }
        val color = figure.element?.color ?: SOFT
        disc(canvas, x, y, radius, faded(color, alpha))
        disc(canvas, x, y, radius * 0.9f, GROUND)
        val symbol = figure.element?.let(icons::element)
        if (symbol != null) {
            drawBitmap(canvas, symbol, x, y, radius * 0.68f, alpha)
        } else {
            shape(canvas, PortalShapes.of(figure.element), x, y, radius * 1.05f, faded(color, alpha))
        }
    }

    private fun drawBitmap(canvas: Canvas, bitmap: Bitmap, x: Float, y: Float, radius: Float, alpha: Float) {
        canvas.save()
        circle.reset()
        circle.addCircle(x, y, radius, Path.Direction.CW)
        canvas.clipPath(circle)
        // Fills the circle, whatever the shape of the picture.
        val factor = radius * 2 / min(bitmap.width, bitmap.height)
        val w = bitmap.width * factor / 2
        val h = bitmap.height * factor / 2
        picture.alpha = (alpha * 255).toInt()
        canvas.drawBitmap(bitmap, null, RectF(x - w, y - h, x + w, y + h), picture)
        canvas.restore()
    }

    private fun drawTopButtons(canvas: Canvas) {
        val gameOn = menu == Menu.GAME || game != null
        button(canvas, 12f, 10f, 154f, 68f, BUTTON, if (gameOn) YELLOW else EDGE) {
            change { menu = if (menu == Menu.GAME) Menu.NONE else Menu.GAME }
        }
        label(canvas, "Game", 26f, 32f, 13f, FAINT, bold, Paint.Align.LEFT)
        label(canvas, game?.shortLabel ?: "All games", 26f, 53f, 16f, INK, bold, Paint.Align.LEFT)

        val itemsOn = panel == Panel.ITEMS
        button(canvas, 162f, 10f, 288f, 68f, if (itemsOn) YELLOW else BUTTON, if (itemsOn) YELLOW else EDGE) {
            open(if (itemsOn) Panel.FIGURES else Panel.ITEMS)
        }
        label(canvas, "Magic Items", 225f, 45f, 17f, if (itemsOn) GROUND else INK, heavy)

        button(
            canvas, STAR.left, STAR.top, STAR.right, STAR.bottom,
            if (onlyFavorites) YELLOW else BUTTON, if (onlyFavorites) YELLOW else EDGE,
        ) { change { onlyFavorites = !onlyFavorites; menu = Menu.NONE } }
        shape(canvas, PortalShapes.STAR, STAR.centerX(), STAR.centerY(), 32f, if (onlyFavorites) GROUND else YELLOW)
    }

    private fun drawBottomButtons(canvas: Canvas) {
        button(canvas, 12f, 474f, 144f, 528f, BUTTON, EDGE, onShowGamePad)
        line.color = INK
        line.strokeWidth = 2.2f
        canvas.drawRoundRect(27f, 493f, 51f, 509f, 4f, 4f, line)
        canvas.drawRect(34f, 497f, 44f, 505f, line)
        label(canvas, "GamePad", 60f, 507f, 16f, INK, bold, Paint.Align.LEFT)
        if (placed.any { it != null }) {
            button(canvas, 236f, 474f, 358f, 528f, BUTTON, EDGE) { placed.indices.forEach(::take) }
            label(canvas, "Remove all", 297f, 507f, 16f, INK)
        }
    }

    private fun drawPanel(canvas: Canvas) {
        box(canvas, 374f, 10f, 610f, 530f, 28f, PANEL)
        var top = 20f
        when (panel) {
            Panel.FIGURES -> {
                val color = element?.color ?: SOFT
                button(canvas, LEFT, top, RIGHT, top + 58, GROUND, color, radius = 18f) {
                    change { menu = if (menu == Menu.ELEMENT) Menu.NONE else Menu.ELEMENT }
                }
                label(canvas, element?.label ?: "Element", LEFT + 18, top + 36, 19f, INK, heavy, Paint.Align.LEFT)
                drawElement(canvas, element, RIGHT - 32, top + 29, 36f)
                top += 68
            }

            Panel.ITEMS -> {
                Category.entries.forEachIndexed { index, entry ->
                    val x = LEFT + (index % 2) * 111
                    val y = top + (index / 2) * 56
                    tab(canvas, entry.label, x, y, category == entry) { change { category = entry } }
                }
                top += 116
            }

            Panel.SWAPPER -> {
                tab(canvas, "Top", LEFT, top, !showsBottoms) { change { showsBottoms = false } }
                tab(canvas, "Bottom", LEFT + 111, top, showsBottoms) { change { showsBottoms = true } }
                top += 60
            }
        }
        if (panel == Panel.FIGURES && menu == Menu.ELEMENT) {
            drawElementMenu(canvas, top)
            return
        }
        drawList(canvas, top, drawPanelFooter(canvas))
    }

    /** Returns where the list has to end. */
    private fun drawPanelFooter(canvas: Canvas): Float {
        val progress = icons.progress
        return when {
            panel == Panel.SWAPPER -> {
                button(canvas, LEFT, 468f, RIGHT, 520f, YELLOW, YELLOW) { open(Panel.FIGURES) }
                label(canvas, "Done", (LEFT + RIGHT) / 2, 500f, 18f, GROUND, heavy)
                460f
            }

            progress != null -> {
                box(canvas, LEFT, 474f, RIGHT, 520f, 14f, GROUND)
                val done = progress.first.toFloat() / progress.second.coerceAtLeast(1)
                box(canvas, LEFT, 474f, LEFT + 28 + (RIGHT - LEFT - 28) * done, 520f, 14f, 0xFF35596A.toInt())
                label(canvas, "Icons ${progress.first} of ${progress.second}", (LEFT + RIGHT) / 2, 502f, 15f, INK)
                466f
            }

            icons.canDownload(figures) -> {
                button(canvas, LEFT, 474f, RIGHT, 520f, BUTTON, EDGE) { icons.download(figures) }
                label(canvas, icons.message ?: "Download icons", (LEFT + RIGHT) / 2, 502f, if (icons.message == null) 16f else 13f, INK)
                466f
            }

            else -> 520f
        }
    }

    private fun drawElementMenu(canvas: Canvas, top: Float) {
        val choices = listOf<PortalElement?>(null) + PortalElement.entries
        choices.forEachIndexed { index, choice ->
            val x = LEFT + (index % 3) * COLUMN
            val y = top + (index / 3) * 96
            button(canvas, x, y, x + 66, y + 88, GROUND, if (element == choice) YELLOW else EDGE) {
                change { element = choice; menu = Menu.NONE }
            }
            drawElement(canvas, choice, x + 33, y + 34, 40f)
            label(canvas, choice?.label ?: "All", x + 33, y + 75, 14f, INK)
        }
    }

    private fun drawElement(canvas: Canvas, element: PortalElement?, x: Float, y: Float, size: Float) {
        val bitmap = element?.let(icons::element)
        if (bitmap != null) {
            drawBitmap(canvas, bitmap, x, y, size / 2 + 2, 1f)
        } else {
            shape(canvas, PortalShapes.of(element), x, y, size, element?.color ?: SOFT)
        }
    }

    private fun drawList(canvas: Canvas, top: Float, bottom: Float) {
        listBounds.set(LEFT - 6, top, RIGHT + 6, bottom)
        val list = visibleFigures()
        val rows = (list.size + 2) / 3
        maxScroll = (rows * ROW - (bottom - top)).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, maxScroll)
        if (list.isEmpty()) {
            val lines = if (figures.isEmpty()) {
                listOf("No .sky files yet.", "Put them in Cemu's folder", "emulatedUSBDevices/", "skylanders")
            } else {
                listOf("No figures match", "these filters.")
            }
            lines.forEachIndexed { index, line ->
                label(canvas, line, (LEFT + RIGHT) / 2, top + 40 + index * 23, 16f, PALE)
            }
            return
        }
        canvas.save()
        canvas.clipRect(listBounds)
        list.forEachIndexed { index, figure ->
            val x = LEFT + (index % 3) * COLUMN + 33
            val y = top + (index / 3) * ROW - scroll
            if (y > bottom || y + ROW < top) return@forEachIndexed
            val isUsed = placed.any { it?.path == figure.path } || drag?.figure?.path == figure.path
            val alpha = if (isUsed) 0.38f else 1f
            val isHalf = panel == Panel.SWAPPER
            if (isHalf) {
                canvas.save()
                if (showsBottoms) canvas.clipRect(x - 34, y + 34, x + 34, y + 67) else canvas.clipRect(x - 34, y, x + 34, y + 32)
            }
            drawFigure(canvas, figure, x, y + 33, 33f, alpha)
            if (isHalf) canvas.restore()
            if (figure.fileName in favorites) {
                shape(canvas, PortalShapes.STAR, x + 24, y + 10, 25f, GROUND)
                shape(canvas, PortalShapes.STAR, x + 24, y + 10, 18f, YELLOW)
            }
            text.typeface = bold
            text.textSize = 13f
            val lines = wrap(figure.name, COLUMN - 2)
            lines.forEachIndexed { at, part ->
                label(canvas, part, x, y + 81 + at * 14, 13f, faded(INK, alpha))
            }
            val bounds = RectF(x - 35, maxOf(y, top), x + 35, min(y + ROW, bottom))
            if (bounds.height() > 0) {
                targets += Target(bounds, figure, inList = true) { choose(figure) }
            }
        }
        canvas.restore()
    }

    private fun drawGameMenu(canvas: Canvas) {
        // Covers what lies under it, so that a press beside the choices only closes the menu.
        targets += Target(RectF(0f, 72f, WIDTH, HEIGHT)) { change { menu = Menu.NONE } }
        box(canvas, 12f, 76f, 262f, 510f, 20f, YELLOW)
        box(canvas, 14f, 78f, 260f, 508f, 18f, GROUND)
        (listOf<PortalGame?>(null) + PortalGame.entries).forEachIndexed { index, choice ->
            val y = 86f + index * 60
            val isOn = game == choice
            val color = if (isOn) YELLOW else BUTTON
            button(canvas, 22f, y, 252f, y + 55, color, color, radius = 13f) {
                change { game = choice; menu = Menu.NONE }
            }
            label(canvas, choice?.label ?: "All games", 36f, y + 34, 17f, if (isOn) GROUND else INK, bold, Paint.Align.LEFT)
        }
    }

    private fun drawDrag(canvas: Canvas) {
        val current = drag ?: return
        disc(canvas, current.x, current.y + 10, 54f, 0x66000000)
        drawFigure(canvas, current.figure, current.x, current.y, 52f, 1f)
    }

    private fun disc(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        fill.color = color
        canvas.drawCircle(x, y, radius, fill)
    }

    private fun box(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int) {
        fill.color = color
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, fill)
    }

    private fun button(
        canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int, edge: Int,
        radius: Float = 16f, onTap: () -> Unit,
    ) {
        box(canvas, left, top, right, bottom, radius, edge)
        box(canvas, left + 2, top + 2, right - 2, bottom - 2, radius - 2, color)
        targets += Target(RectF(left, top, right, bottom), onTap = onTap)
    }

    private fun button(
        canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int, edge: Int, onTap: () -> Unit,
    ) = button(canvas, left, top, right, bottom, color, edge, 16f, onTap)

    private fun tab(canvas: Canvas, label: String, x: Float, y: Float, isOn: Boolean, onTap: () -> Unit) {
        button(canvas, x, y, x + 105, y + 50, if (isOn) YELLOW else GROUND, if (isOn) YELLOW else EDGE, 14f, onTap)
        label(canvas, label, x + 52.5f, y + 31, 15f, if (isOn) GROUND else INK)
    }

    private fun label(
        canvas: Canvas, value: String, x: Float, baseline: Float, size: Float, color: Int,
        typeface: Typeface = bold, align: Paint.Align = Paint.Align.CENTER,
    ) {
        text.typeface = typeface
        text.textSize = size
        text.textAlign = align
        text.color = color
        canvas.drawText(value, x, baseline, text)
    }

    private fun shape(canvas: Canvas, data: String, x: Float, y: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(x - size / 2, y - size / 2)
        canvas.scale(size / 24, size / 24)
        fill.color = color
        canvas.drawPath(shapes.getOrPut(data) { PortalShapes.parse(data) }, fill)
        canvas.restore()
    }

    /** One line, or two if the name does not fit on one. Uses the size and typeface that are set. */
    private fun wrap(value: String, width: Float): List<String> {
        if (text.measureText(value) <= width) return listOf(value)
        val words = value.split(' ')
        var count = words.size - 1
        while (count > 1 && text.measureText(words.take(count).joinToString(" ")) > width) count--
        if (count < 1) return listOf(shorten(value, width))
        return listOf(
            shorten(words.take(count).joinToString(" "), width),
            shorten(words.drop(count).joinToString(" "), width),
        )
    }

    private fun shorten(value: String, width: Float): String {
        if (text.measureText(value) <= width) return value
        var length = value.length - 1
        while (length > 1 && text.measureText(value.take(length) + "…") > width) length--
        return value.take(length).trimEnd() + "…"
    }

    private fun faded(color: Int, alpha: Float) =
        ((color ushr 24) * alpha).toInt() shl 24 or (color and 0xFFFFFF)

    private fun wavyRim(radius: Float, depth: Float): Path {
        val path = Path()
        for (step in 0..180) {
            val angle = step / 180.0 * PI * 2
            val reach = radius + depth * sin(13 * angle) + depth / 2 * sin(8 * angle + 1)
            val x = (CENTER_X + reach * cos(angle)).toFloat()
            val y = (CENTER_Y + reach * sin(angle)).toFloat()
            if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    // endregion
    // region Touch

    private val liftOnHold = Runnable {
        val target = pressed ?: return@Runnable
        if (!isScrolling && drag == null) lift(target, downX, downY)
    }

    private fun lift(target: Target, x: Float, y: Float) {
        val figure = target.figure ?: return
        drag = Drag(figure, target.fromSlot, x, y)
        menu = Menu.NONE
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = (event.x - offsetX) / viewScale
        val y = (event.y - offsetY) / viewScale
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                velocity = 0f
                downX = x
                downY = y
                lastY = y
                lastTime = event.eventTime
                isScrolling = false
                pressed = targets.lastOrNull { it.bounds.contains(x, y) }
                if (pressed?.figure != null) main.postDelayed(liftOnHold, HOLD_MILLIS)
            }

            MotionEvent.ACTION_MOVE -> move(x, y, event.eventTime)

            MotionEvent.ACTION_UP -> {
                main.removeCallbacks(liftOnHold)
                val current = drag
                if (current != null) {
                    drag = null
                    drop(current, x, y)
                } else if (!isScrolling && hypot(x - downX, y - downY) < SLOP) {
                    pressed?.onTap?.invoke()
                }
                finishTouch()
            }

            MotionEvent.ACTION_CANCEL -> {
                main.removeCallbacks(liftOnHold)
                drag = null
                finishTouch()
            }
        }
        return true
    }

    private fun finishTouch() {
        pressed = null
        isScrolling = false
        lastFrame = 0
        invalidate()
    }

    private fun move(x: Float, y: Float, time: Long) {
        drag?.let {
            it.x = x
            it.y = y
            invalidate()
            return
        }
        if (isScrolling) {
            val elapsed = (time - lastTime).coerceAtLeast(1)
            scroll = (scroll + lastY - y).coerceIn(0f, maxScroll)
            velocity = 0.6f * (lastY - y) / elapsed + 0.4f * velocity
            lastY = y
            lastTime = time
            invalidate()
            return
        }
        val dx = x - downX
        val dy = y - downY
        if (hypot(dx, dy) < SLOP) return
        val target = pressed
        val overList = listBounds.contains(downX, downY) && menu == Menu.NONE
        if (target?.figure != null && (!target.inList || abs(dx) > abs(dy))) {
            main.removeCallbacks(liftOnHold)
            lift(target, x, y)
        } else if (overList) {
            main.removeCallbacks(liftOnHold)
            isScrolling = true
            lastY = y
            lastTime = time
        }
    }

    private fun drop(current: Drag, x: Float, y: Float) {
        val isOnPortal = hypot(x - CENTER_X, y - CENTER_Y) < PORTAL_REACH
        when {
            current.fromSlot != null -> if (!isOnPortal) take(current.fromSlot)
            STAR.contains(x, y) -> toggleFavorite(current.figure)
            isOnPortal -> choose(current.figure)
        }
    }

    private fun advanceScroll() {
        if (isScrolling || abs(velocity) < 0.02f || maxScroll == 0f) {
            lastFrame = 0
            return
        }
        val now = System.nanoTime() / 1_000_000
        if (lastFrame != 0L) {
            val elapsed = (now - lastFrame).coerceIn(1, 50)
            scroll = (scroll + velocity * elapsed).coerceIn(0f, maxScroll)
            repeat(elapsed.toInt()) { velocity *= 0.996f }
            if (scroll == 0f || scroll == maxScroll) velocity = 0f
        }
        lastFrame = now
        postInvalidateOnAnimation()
    }

    // endregion

    private companion object {
        const val WIDTH = 620f
        const val HEIGHT = 540f
        const val CENTER_X = 190f
        const val CENTER_Y = 274f
        const val PORTAL_REACH = 172f
        const val LEFT = 384f
        const val RIGHT = 600f
        const val COLUMN = 75f
        const val ROW = 104f
        const val SLOP = 8f
        const val HOLD_MILLIS = 350L
        const val REPLACE_MILLIS = 500L
        val STAR = RectF(296f, 10f, 358f, 68f)

        const val GROUND = 0xFF10212A.toInt()
        const val DEEP = 0xFF0C1A21.toInt()
        const val HALO = 0xFF17303B.toInt()
        const val PANEL = 0xFF1B3541.toInt()
        const val BUTTON = 0xFF1D3A47.toInt()
        const val EDGE = 0xFF35596A.toInt()
        const val INK = 0xFFF2F7F5.toInt()
        const val PALE = 0xFFC9DADD.toInt()
        const val SOFT = 0xFFC9DADD.toInt()
        const val FAINT = 0xFFA9C3C9.toInt()
        const val YELLOW = 0xFFFFD23F.toInt()
    }
}
