package info.cemu.cemu.emulation.portal

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** The moving part, under [PortalView], so that the buttons and the list are not drawn again for each frame. */
@SuppressLint("ViewConstructor")
class PortalStageView(context: Context, private val portal: PortalView) : View(context) {
    init {
        portal.stageView = this
    }

    override fun onDraw(canvas: Canvas) = portal.drawStage(canvas)
}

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
    private enum class Panel { FIGURES, ITEMS, SWAPPER, INFO }
    private enum class Menu { NONE, ELEMENT, GAME }
    private enum class Sort(val label: String) { LEVEL("Level"), GOLD("Gold") }
    private enum class Category(val label: String, val kind: PortalKind) {
        ITEMS("Items", PortalKind.ITEM),
        TRAPS("Traps", PortalKind.TRAP),
        VEHICLES("Vehicles", PortalKind.VEHICLE),
        CRYSTALS("Crystals", PortalKind.CRYSTAL),
    }

    /** The parts of the list with magic items, from top to bottom. */
    private enum class Section(val heading: String?) {
        ITEMS(null), ADVENTURE_PACKS("Adventure Packs");

        companion object {
            fun of(figure: PortalFigure) = if (figure.kind == PortalKind.LEVEL) ADVENTURE_PACKS else ITEMS
        }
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

    /** From high to low, or null for the usual order. */
    private var sort: Sort? = null
    private val progress = HashMap<String, PortalProgress?>()
    private val villains = HashMap<String, String?>()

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
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val heavy = Typeface.create("sans-serif-black", Typeface.NORMAL)
    private val bold = Typeface.create("sans-serif", Typeface.BOLD)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shapes = HashMap<String, Path>()
    private val circle = Path()
    private val place = RectF()
    private val shades = HashMap<Long, Shader>()
    private val stage = PortalStage(CENTER_X, CENTER_Y)

    /** What the stage shows: the figure, or the top and the bottom half. */
    private var shown: Pair<PortalFigure?, PortalFigure?> = placed[0] to placed[1]
    private var gone: Pair<PortalFigure?, PortalFigure?> = null to null
    private val arrivals = LongArray(PORTAL_SLOT_COUNT)
    private var hintUntil = 0L
    private val nextFrame = Runnable { stageView?.invalidate() }
    var stageView: View? = null

    init {
        isHapticFeedbackEnabled = true
        // Keeps what is drawn here as one picture until it changes.
        setLayerType(LAYER_TYPE_HARDWARE, null)
        reload()
        shown = placed[0] to placed[1]
        (placed[0] ?: placed[1])?.let { stage.show(it.element, it.element?.color ?: SOFT) }
    }

    fun reload() {
        for (slot in placed.indices) {
            if (placed[slot] != null && !backend.isOccupied(slot)) placed[slot] = null
        }
        figures = backend.figures()
        progress.clear()
        villains.clear()
        refresh()
    }

    fun iconsChanged() = refresh()

    private fun refresh() {
        invalidate()
        stageView?.invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        showProgress()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        main.removeCallbacks(liftOnHold)
        main.removeCallbacks(nextFrame)
        main.removeCallbacks(followGame)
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
        arrivals[slot] = System.nanoTime()
        // A game has to notice that the old figure is gone before the new one arrives.
        val load = {
            if (placed[slot] === figure && !backend.load(figure.path, slot)) {
                placed[slot] = null
                refresh()
            }
        }
        if (replaces) main.postDelayed(load, REPLACE_MILLIS) else load()
        showProgress()
        refresh()
    }

    private fun take(slot: Int) {
        if (placed[slot] == null) return
        val figure = placed[slot]
        placed[slot] = null
        backend.clear(slot)
        figure?.let {
            progress.remove(it.path)
            villains.remove(it.path)
        }
        if (panel == Panel.INFO && characters().isEmpty()) open(Panel.FIGURES)
        refresh()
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
        // The next thing to choose is nearly always a Skylander.
        if (panel == Panel.ITEMS) open(Panel.FIGURES)
    }

    private fun showHint() {
        hintUntil = System.currentTimeMillis() + HINT_MILLIS
        refresh()
    }

    private fun toggleFavorite(figure: PortalFigure) {
        favorites = if (figure.fileName in favorites) favorites - figure.fileName else favorites + figure.fileName
        preferences.favorites = favorites
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        refresh()
    }

    private fun open(next: Panel) {
        panel = next
        menu = Menu.NONE
        resetScroll()
        showProgress()
        refresh()
    }

    private fun characters() = placed.filterNotNull().filter { it.kind.isCharacter }

    private fun progressOf(figure: PortalFigure): PortalProgress? {
        if (figure.path !in progress) progress[figure.path] = backend.progress(figure)
        return progress[figure.path]
    }

    private fun villainOf(figure: PortalFigure): String? {
        if (figure.kind != PortalKind.TRAP) return null
        if (figure.path !in villains) villains[figure.path] = backend.villain(figure)
        return villains[figure.path]
    }

    private fun trap() = placed[PortalKind.TRAP.slot]?.takeIf { it.kind == PortalKind.TRAP }

    /** Reads what the Skylanders on the portal have earned, and who is in the trap, and keeps doing so while that is on the screen. */
    private fun showProgress() {
        main.removeCallbacks(followGame)
        if (panel == Panel.INFO || sort != null || trap() != null) followGame.run()
    }

    private val followGame: Runnable = object : Runnable {
        override fun run() {
            // The list must not change its order under a finger.
            if (drag == null && pressed == null) {
                var isChanged = false
                for (figure in characters()) {
                    val now = backend.progress(figure) ?: continue
                    if (progress.put(figure.path, now) != now) isChanged = true
                }
                trap()?.let {
                    val now = backend.villain(it)
                    if (villains.put(it.path, now) != now) isChanged = true
                }
                if (isChanged) refresh()
            }
            main.postDelayed(this, FOLLOW_MILLIS)
        }
    }

    private fun resetScroll() {
        scroll = 0f
        velocity = 0f
    }

    private inline fun change(block: () -> Unit) {
        block()
        resetScroll()
        refresh()
    }

    private fun visibleFigures(): List<PortalFigure> {
        val list = figures.filter(::isVisible)
        return when {
            panel == Panel.ITEMS -> list.sortedBy { Section.of(it) }
            panel != Panel.FIGURES -> list
            sort == Sort.LEVEL -> list.sortedByDescending { progressOf(it)?.experience ?: -1 }
            sort == Sort.GOLD -> list.sortedByDescending { progressOf(it)?.gold ?: -1 }
            else -> list
        }
    }

    private fun isVisible(it: PortalFigure): Boolean {
        return when (panel) {
            Panel.INFO -> false
            Panel.SWAPPER -> it.kind == if (showsBottoms) PortalKind.BOTTOM else PortalKind.TOP
            Panel.ITEMS -> passes(it) &&
                (it.kind == category.kind || category == Category.ITEMS && it.kind == PortalKind.LEVEL)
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
        addPortalTargets()
        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.scale(viewScale, viewScale)
        drawTopButtons(canvas)
        drawBottomButtons(canvas)
        drawPanel(canvas)
        if (menu == Menu.GAME) drawGameMenu(canvas)
        drawDrag(canvas)
        canvas.restore()
        advanceScroll()
    }

    fun drawStage(canvas: Canvas) {
        canvas.drawColor(0xFF0B161D.toInt())
        followPortal()
        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.scale(viewScale, viewScale)
        stage.drawGround(canvas, WIDTH, HEIGHT)
        drawPortal(canvas)
        canvas.restore()
        main.removeCallbacks(nextFrame)
        if (stage.isStill) {
            val hintLeft = hintUntil - System.currentTimeMillis()
            if (hintLeft > 0) main.postDelayed(nextFrame, hintLeft)
            return
        }
        val isBusy = stage.isBusy || placed.indices.any { placed[it] != null && sinceArrival(it) < 0.4f }
        // The whirlpool is slow, and the game needs the time more.
        if (isBusy) stageView?.postInvalidateOnAnimation() else main.postDelayed(nextFrame, CALM_FRAME_MILLIS)
    }

    /** Where the figures on the portal can be picked up. */
    private fun addPortalTargets() {
        val top = placed[0]
        val bottom = placed[1]
        val left = CENTER_X - 84
        val right = CENTER_X + 84
        if (top?.kind == PortalKind.TOP || bottom != null) {
            top?.let { targets += Target(RectF(left, CENTER_Y - 84, right, CENTER_Y), it, 0) }
            bottom?.let { targets += Target(RectF(left, CENTER_Y, right, CENTER_Y + 84), it, 1) }
        } else if (top != null) {
            targets += Target(RectF(left, CENTER_Y - 84, right, CENTER_Y + 84), top, 0)
        }
        for ((slot, place) in BESIDE) {
            val (x, y) = place
            val figure = placed[slot] ?: continue
            targets += Target(RectF(x - 42, y - 42, x + 42, y + 42), figure, slot)
        }
    }

    /** Tells the stage when another figure stands on the portal than it shows. */
    private fun followPortal() {
        stage.isStill = !ValueAnimator.areAnimatorsEnabled()
        stage.advance()
        val present = placed[0] to placed[1]
        if (present.first === shown.first && present.second === shown.second) return
        gone = shown
        shown = present
        val figure = present.first ?: present.second
        if (figure == null) stage.leave() else stage.enter(figure.element, figure.element?.color ?: SOFT)
    }

    private fun sinceArrival(slot: Int) = (System.nanoTime() - arrivals[slot]) / 1e9f

    private fun drawPortal(canvas: Canvas) {
        val dragged = drag?.takeIf { it.fromSlot == null }?.figure
        stage.drawPortal(canvas, dragged?.let { it.element?.color ?: SOFT })

        val left = stage.sinceLeaving
        if (left < PortalStage.LEAVE_SECONDS) {
            val way = PortalStage.step(left, 0f, PortalStage.LEAVE_SECONDS)
            drawMain(canvas, gone, 1 - way * 0.95f, 1 - way * 0.4f, -way * 20)
        }
        val (top, bottom) = shown
        val isSwapper = top?.kind == PortalKind.TOP || bottom != null
        val since = stage.sinceEntry
        if (top != null || bottom != null) {
            if (since > 0.16f) {
                val way = PortalStage.step(since, 0.16f, 0.62f)
                val sway = if (stage.isStill) 0f else sin((since - 0.9f) * 1.8f) * 3 * PortalStage.step(since, 0.9f, 1.6f)
                drawMain(
                    canvas, shown, 2.1f - 1.1f * PortalStage.overshoot(way), PortalStage.step(since, 0.16f, 0.3f),
                    -150 * (1 - PortalStage.easeOut(way)) + sway,
                )
            }
        } else if (!backend.isPortalEmulated()) {
            disc(canvas, CENTER_X, CENTER_Y, 128f, 0xE60C1A21.toInt())
            label(canvas, "The portal is off", CENTER_X, CENTER_Y - 26, 21f, INK, heavy)
            label(canvas, "Turn on Emulate Skylander", CENTER_X, CENTER_Y + 4, 15f, PALE)
            label(canvas, "Portal in Settings, then", CENTER_X, CENTER_Y + 25, 15f, PALE)
            label(canvas, "restart the game", CENTER_X, CENTER_Y + 46, 15f, PALE)
        }
        stage.drawFront(canvas)
        for ((slot, place) in BESIDE) drawBeside(canvas, slot, place.first, place.second)

        val name = when {
            !isSwapper -> top?.name
            top == null || bottom == null -> null
            else -> PortalCatalog.swapperName(top.name, bottom.name)
        }
        val color = (top ?: bottom)?.element?.color ?: SOFT
        when {
            System.currentTimeMillis() < hintUntil -> plate(canvas, "Drag it onto the portal", 91f, 16f, WHITE, 1f)
            name != null -> {
                val way = PortalStage.step(since, 0.55f, 0.85f)
                if (way > 0) plate(canvas, name, 95f, 21f, color, PortalStage.overshoot(way))
            }
            dragged != null && shown.first == null && shown.second == null -> plate(canvas, "Drop here", 91f, 16f, dragged.element?.color ?: SOFT, 1f)
            isSwapper -> plate(canvas, if (top == null) "Choose a top half" else "Choose a bottom half", 91f, 16f, SOFT, 1f)
            else -> if (backend.isPortalEmulated()) plate(canvas, "Drag a figure here", 91f, 16f, 0xFFDFE8FB.toInt(), 1f)
        }
    }

    /** The figure in the middle, or the two halves of a swapper. */
    private fun drawMain(
        canvas: Canvas, figures: Pair<PortalFigure?, PortalFigure?>, size: Float, alpha: Float, shift: Float,
    ) {
        val (top, bottom) = figures
        if (top == null && bottom == null) return
        canvas.save()
        canvas.translate(CENTER_X, CENTER_Y + shift)
        canvas.scale(size, size)
        disc(canvas, 0f, 5f, 86f, faded(0x80000000.toInt(), alpha))
        if (top?.kind == PortalKind.TOP || bottom != null) {
            disc(canvas, 0f, 0f, 84f, faded(DEEP, alpha))
            top?.let { drawHalf(canvas, it, 0, alpha, -84f, -2f) }
            bottom?.let {
                drawHalf(canvas, it, 1, alpha, 2f, 84f)
                drawBadge(canvas, it, 0f, 0f, 84f, if (drag?.fromSlot == 1) alpha * 0.3f else alpha)
            }
        } else if (top != null) {
            val seen = if (drag?.fromSlot == 0) alpha * 0.3f else alpha
            drawFigure(canvas, top, 0f, 0f, 84f, seen, true)
            drawBadge(canvas, top, 0f, 0f, 84f, seen)
        }
        canvas.restore()
    }

    private fun drawHalf(canvas: Canvas, figure: PortalFigure, slot: Int, alpha: Float, from: Float, to: Float) {
        canvas.save()
        canvas.clipRect(-84f, from, 84f, to)
        drawFigure(canvas, figure, 0f, 0f, 84f, if (drag?.fromSlot == slot) alpha * 0.3f else alpha, true)
        canvas.restore()
    }

    /** A magic item, trap, vehicle or adventure pack. */
    private fun drawBeside(canvas: Canvas, slot: Int, x: Float, y: Float) {
        val figure = placed[slot] ?: return
        val size = if (stage.isStill) 1f else PortalStage.overshoot(PortalStage.step(sinceArrival(slot), 0f, 0.35f))
        val alpha = if (drag?.fromSlot == slot) 0.3f else 1f
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size.coerceAtLeast(0.01f), size.coerceAtLeast(0.01f))
        disc(canvas, 0f, 3f, 45f, faded(0xFF081117.toInt(), alpha))
        drawFigure(canvas, figure, 0f, 0f, 42f, alpha, true)
        drawBadge(canvas, figure, 0f, 0f, 42f, alpha)
        canvas.restore()
    }

    private fun plate(canvas: Canvas, value: String, y: Float, textSize: Float, color: Int, size: Float) {
        text.typeface = heavy
        text.textSize = textSize
        val shown = shorten(value, 270f)
        val reach = textSize * 0.95f
        val half = text.measureText(shown) / 2 + textSize * 1.25f
        circle.reset()
        circle.moveTo(-half, 0f)
        circle.lineTo(-half + reach * 0.7f, -reach)
        circle.lineTo(half - reach * 0.7f, -reach)
        circle.lineTo(half, 0f)
        circle.lineTo(half - reach * 0.7f, reach)
        circle.lineTo(-half + reach * 0.7f, reach)
        circle.close()
        canvas.save()
        canvas.translate(CENTER_X, y)
        canvas.scale(size, size)
        fill.color = 0xFF0D1B23.toInt()
        canvas.drawPath(circle, fill)
        line.color = color
        line.strokeWidth = 3f
        canvas.drawPath(circle, line)
        label(canvas, shown, 0f, textSize * 0.36f, textSize, INK, heavy)
        canvas.restore()
    }

    /** The picture of a figure in a circle, or its element's symbol with a ring when there is none. */
    private fun drawFigure(
        canvas: Canvas, figure: PortalFigure, x: Float, y: Float, radius: Float, alpha: Float, isLarge: Boolean = false,
    ) {
        val found = villainOf(figure)?.let { icons.villain(it, isLarge) } ?: icons.figure(figure, isLarge)
        if (found != null && found.isRound) {
            drawPicture(canvas, found, x, y, radius, alpha)
            return
        }
        val color = figure.element?.color ?: SOFT
        disc(canvas, x, y, radius, faded(color, alpha))
        if (found != null && found.fills) {
            // Shines through where the picture is empty.
            disc(canvas, x, y, radius * 0.93f, faded(PortalStage.mix(color, GROUND, 0.72f), alpha))
            drawPicture(canvas, found, x, y, radius * 0.93f, alpha)
            return
        }
        disc(canvas, x, y, radius * 0.9f, faded(GROUND, alpha))
        if (found != null) {
            drawPicture(canvas, found, x, y, radius * 0.88f, alpha)
            return
        }
        val symbol = figure.element?.let(icons::element)
        if (symbol != null) {
            drawPicture(canvas, symbol, x, y, radius * 0.68f, alpha)
        } else {
            shape(canvas, PortalShapes.of(figure), x, y, radius * 1.05f, faded(color, alpha))
        }
    }

    /** The sign at the lower right: how it moves, its battle class, or of which element a trap with a villain is. */
    private fun drawBadge(canvas: Canvas, figure: PortalFigure, x: Float, y: Float, radius: Float, alpha: Float) {
        val size = maxOf(radius * 0.3f, 13.5f)
        val atX = x + radius * 0.68f
        val atY = y + radius * 0.68f
        val villain = villainOf(figure)
        if (villain != null) {
            val element = figure.element ?: return
            // Without a picture of the villain, the trap itself is shown.
            if (icons.villain(villain) == null) return
            disc(canvas, atX, atY, size + 1.5f, faded(GROUND, alpha))
            val symbol = icons.element(element)
            if (symbol != null) {
                drawPicture(canvas, symbol, atX, atY, size, alpha)
            } else {
                shape(canvas, PortalShapes.of(element), atX, atY, size * 1.6f, faded(element.color, alpha))
            }
            return
        }
        val sign = PortalSymbol.of(figure.id) ?: return
        val found = icons.symbol(sign) ?: return
        if (sign.isHexagon) {
            shape(canvas, PortalShapes.HEXAGON, atX, atY, size * 2.6f, faded(GROUND, alpha))
            drawPicture(canvas, found, atX, atY, size * 1.12f, alpha)
        } else {
            disc(canvas, atX, atY, size + 1.5f, faded(GROUND, alpha))
            drawPicture(canvas, found, atX, atY, size, alpha)
        }
    }

    private fun drawPicture(canvas: Canvas, found: PortalPicture, x: Float, y: Float, radius: Float, alpha: Float) {
        picture.alpha = (alpha * 255).toInt()
        place.set(x - radius, y - radius, x + radius, y + radius)
        canvas.drawBitmap(found.bitmap, null, place, picture)
    }

    private fun drawTopButtons(canvas: Canvas) {
        box(canvas, 12f, 12f, 358f, 56f, 14f, BAR)
        divider(canvas, 149.5f)
        divider(canvas, 299.5f)

        val gameInk = segment(canvas, 12f, 12f, 149f, menu == Menu.GAME || game != null) {
            change { menu = if (menu == Menu.GAME) Menu.NONE else Menu.GAME }
        }
        val name = game?.shortLabel ?: "All games"
        label(canvas, name, 71f, 39.5f, 16f, gameInk)
        shape(canvas, PortalShapes.CHEVRON, 71f + text.measureText(name) / 2 + 13, 34.5f, 16f, gameInk)

        val itemsOn = panel == Panel.ITEMS
        val itemsInk = segment(canvas, 150f, 12f, 299f, itemsOn) { open(if (itemsOn) Panel.FIGURES else Panel.ITEMS) }
        label(canvas, "Magic Items", 224.5f, 39.5f, 16f, itemsInk)

        val starInk = segment(canvas, 300f, 12f, 358f, onlyFavorites) {
            change { onlyFavorites = !onlyFavorites; menu = Menu.NONE }
        }
        shape(canvas, PortalShapes.STAR, 329f, 34f, 26f, starInk)
    }

    private fun drawBottomButtons(canvas: Canvas) {
        val hasInfo = characters().isNotEmpty()
        val hasRemove = placed.any { it != null }
        val end = if (hasInfo) 143f else if (hasRemove) 185f else 140f
        box(canvas, 12f, 484f, if (hasRemove) 358f else end, 528f, 14f, BAR)

        segment(canvas, 12f, 484f, end, false, onShowGamePad)
        val x = (12 + end) / 2
        line.color = INK
        line.strokeWidth = 2f
        canvas.drawRoundRect(x - 51, 499f, x - 29, 513f, 3.5f, 3.5f, line)
        canvas.drawRect(x - 45, 502.5f, x - 35, 509.5f, line)
        label(canvas, "GamePad", x + 15, 511.5f, 16f, INK)
        if (hasRemove) divider(canvas, end + 0.5f, 506f)
        if (hasInfo) {
            divider(canvas, 238.5f, 506f)
            val isOn = panel == Panel.INFO
            val ink = segment(canvas, 144f, 484f, 238f, isOn) { open(if (isOn) Panel.FIGURES else Panel.INFO) }
            line.color = ink
            line.strokeWidth = 2f
            canvas.drawCircle(174f, 506f, 8.5f, line)
            box(canvas, 172.8f, 505f, 175.2f, 510.5f, 1.2f, ink)
            disc(canvas, 174f, 501.7f, 1.4f, ink)
            label(canvas, "Info", 204f, 511.5f, 16f, ink)
        }
        if (hasRemove) {
            val from = if (hasInfo) 239f else 186f
            segment(canvas, from, 484f, 358f, false) { placed.indices.forEach(::take) }
            label(canvas, "Remove all", (from + 358) / 2, 511.5f, 16f, INK)
        }
    }

    /** One part of a bar with buttons. Returns the colour of what is written on it. */
    private fun segment(canvas: Canvas, left: Float, top: Float, right: Float, isOn: Boolean, onTap: () -> Unit): Int {
        if (isOn) box(canvas, left, top, right, top + 44, 14f, WHITE)
        targets += Target(RectF(left, top - 6, right, top + 50), onTap = onTap)
        return if (isOn) BAR else INK
    }

    private fun divider(canvas: Canvas, x: Float, y: Float = 34f) {
        box(canvas, x - 0.5f, y - 10, x + 0.5f, y + 10, 0f, DIVIDER)
    }

    private fun drawPanel(canvas: Canvas) {
        box(canvas, 374f, 10f, 610f, 530f, 28f, 0xFF3A6070.toInt())
        slope(canvas, 376f, 12f, 608f, 528f, 26f, 0xFF21414F.toInt(), 0xFF142A35.toInt())
        var top = 20f
        when (panel) {
            Panel.INFO -> {
                drawInfo(canvas, top)
                return
            }

            Panel.FIGURES -> {
                val isOn = element != null
                val ink = if (isOn) CARD else INK
                box(canvas, LEFT, top, RIGHT, top + 44, 14f, if (isOn) WHITE else CARD)
                targets += Target(RectF(LEFT, top, RIGHT, top + 46)) {
                    change { menu = if (menu == Menu.ELEMENT) Menu.NONE else Menu.ELEMENT }
                }
                drawElement(canvas, element, LEFT + 25, top + 22, 22f, if (isOn) CARD else SOFT)
                label(canvas, element?.label ?: "All elements", LEFT + 46, top + 27.5f, 16f, ink, bold, Paint.Align.LEFT)
                shape(canvas, PortalShapes.CHEVRON, RIGHT - 22, top + 22.5f, 16f, ink)
                top += 50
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
        if (panel == Panel.FIGURES) {
            box(canvas, LEFT, top + 43, RIGHT, top + 44, 0f, EDGE)
            Sort.entries.forEachIndexed { index, entry ->
                val x = LEFT + index * 108
                val isOn = sort == entry
                val ink = if (isOn) WHITE else PALE
                if (isOn) box(canvas, x, top + 41, x + 108, top + 44, 0f, WHITE)
                targets += Target(RectF(x, top, x + 108, top + 46)) {
                    change { sort = if (isOn) null else entry }
                    showProgress()
                }
                label(canvas, entry.label, x + 44, top + 27.5f, 16f, ink)
                shape(canvas, PortalShapes.DOWN, x + 44 + text.measureText(entry.label) / 2 + 14, top + 22, 18f, ink)
            }
            top += 54
        }
        drawList(canvas, top, drawPanelFooter(canvas))
    }

    /** What the Skylander on the portal has earned. */
    private fun drawInfo(canvas: Canvas, start: Float) {
        var top = start
        val present = characters()
        // The halves of a swapper each have their own.
        if (present.size > 1) {
            tab(canvas, "Top", LEFT, top, !showsBottoms) { change { showsBottoms = false } }
            tab(canvas, "Bottom", LEFT + 111, top, showsBottoms) { change { showsBottoms = true } }
            top += 60
        }
        val figure = (if (showsBottoms) present.lastOrNull() else present.firstOrNull()) ?: return
        val color = figure.element?.color ?: SOFT

        drawFigure(canvas, figure, LEFT + 38, top + 38, 36f, 1f, true)
        if (figure.kind != PortalKind.TOP) drawBadge(canvas, figure, LEFT + 38, top + 38, 36f, 1f)
        text.typeface = heavy
        text.textSize = 19f
        val name = wrap(figure.name, 130f)
        val first = top + if (name.size == 1) 34 else 23
        name.forEachIndexed { index, part ->
            label(canvas, part, LEFT + 86, first + index * 22, 19f, INK, heavy, Paint.Align.LEFT)
        }
        figure.element?.let {
            val y = first + (name.size - 1) * 22 + 24
            drawElement(canvas, it, LEFT + 95, y - 5, 19f)
            label(canvas, it.label, LEFT + 110, y, 15f, color, bold, Paint.Align.LEFT)
        }
        top += 84

        val earned = progressOf(figure)
        if (earned == null) {
            rule(canvas, top)
            label(canvas, "The progress of this", LEFT + 8, top + 34, 15f, PALE, bold, Paint.Align.LEFT)
            label(canvas, "figure can't be read", LEFT + 8, top + 54, 15f, PALE, bold, Paint.Align.LEFT)
            return
        }

        // Both halves of a swapper share the level and the gold of the top one.
        if (figure.kind != PortalKind.BOTTOM) top = drawEarned(canvas, earned, color, top)

        val isHalf = figure.kind == PortalKind.TOP || figure.kind == PortalKind.BOTTOM
        val rows = listOfNotNull(
            Triple("Basic", earned.basic, if (isHalf) 3 else 4),
            Triple(earned.path?.label ?: "No path yet", earned.onPath, if (isHalf) 2 else 3),
            Triple("Soul Gem", if (earned.hasSoulGem) 1 else 0, 1),
            // Only some figures can have one.
            if (earned.hasWowPow) Triple("Wow Pow", 1, 1) else null,
        ).map { (title, count, most) -> Triple(title, count.coerceAtMost(most), most) }
        rule(canvas, top)
        label(canvas, "Upgrades", LEFT + 8, top + 33, 18f, INK, bold, Paint.Align.LEFT)
        val total = "${rows.sumOf { it.second }} / ${rows.sumOf { it.third }}"
        label(canvas, total, RIGHT - 8, top + 33, 22f, INK, heavy, Paint.Align.RIGHT)
        rows.forEachIndexed { index, (title, count, most) ->
            val y = top + 62 + index * 34
            val ink = if (index == 1 && earned.path == null) FAINT else INK
            label(canvas, title, LEFT + 8, y + 5.5f, 16f, ink, bold, Paint.Align.LEFT)
            for (place in 0 until most) {
                val x = RIGHT - 19 - (most - 1 - place) * 25
                val (whole, inner) = if (index == 2) GEM else DIAMOND
                if (place < count) {
                    shape(canvas, whole, x, y, 24f, color)
                    outline(canvas, inner, x, y, 24f, 0xFF152C38.toInt(), 1.3f)
                } else {
                    outline(canvas, whole, x, y, 24f, 0xFF7FA3B0.toInt(), 1.6f)
                }
            }
        }
    }

    /** The thin line between the parts of the Info panel. */
    private fun rule(canvas: Canvas, y: Float) = box(canvas, LEFT + 8, y, RIGHT - 8, y + 1, 0f, 0xFF3F6776.toInt())

    /** The level and the gold. Returns where the next part goes. */
    private fun drawEarned(canvas: Canvas, earned: PortalProgress, color: Int, start: Float): Float {
        rule(canvas, start)
        label(canvas, "Level ${earned.level}", LEFT + 8, start + 36, 25f, INK, heavy, Paint.Align.LEFT)
        val limit = when {
            earned.experience == PortalProgress.SPYROS_ADVENTURE_LIMIT -> "Max in Spyro's Adventure"
            earned.experience == PortalProgress.GIANTS_LIMIT -> "Max in Giants"
            earned.nextLevel == null -> "Max level"
            else -> null
        }
        val reached = if (limit != null) 1f else earned.towardsNext
        val right = RIGHT - 8
        box(canvas, LEFT + 8, start + 49, right, start + 63, 7f, CARD)
        if (reached > 0) {
            canvas.save()
            canvas.clipRect(LEFT + 8, start + 49, LEFT + 8 + (RIGHT - LEFT - 16) * reached, start + 63)
            box(canvas, LEFT + 8, start + 49, right, start + 63, 7f, color)
            canvas.restore()
        }
        val experience = limit ?: "${number(earned.experience)} / ${number(earned.nextLevel ?: 0)} XP"
        label(canvas, experience, LEFT + 8, start + 84, 14f, PALE, bold, Paint.Align.LEFT)

        val top = start + 100
        rule(canvas, top)
        label(canvas, number(earned.gold), LEFT + 8, top + 37, 25f, INK, heavy, Paint.Align.LEFT)
        label(canvas, "Gold", LEFT + 17 + text.measureText(number(earned.gold)), top + 37, 16f, PALE, bold, Paint.Align.LEFT)
        return top + 54
    }

    private fun number(value: Int) = String.format(Locale.US, "%,d", value)

    /** The level or the gold above a picture in the list. */
    private fun chip(canvas: Canvas, figure: PortalFigure, x: Float, y: Float, alpha: Float) {
        val earned = progressOf(figure)
        val value = when {
            earned == null -> "–"
            sort == Sort.GOLD -> number(earned.gold)
            else -> "Lv ${earned.level}"
        }
        text.typeface = bold
        text.textSize = 13.5f
        val half = text.measureText(value) / 2 + 9
        box(canvas, x - half, y, x + half, y + 21, 10.5f, faded(CARD, alpha))
        label(canvas, value, x, y + 15.5f, 13.5f, faded(INK, alpha))
    }

    /** Returns where the list has to end. */
    private fun drawPanelFooter(canvas: Canvas): Float {
        val progress = icons.progress
        return when {
            panel == Panel.SWAPPER -> {
                button(canvas, LEFT, 468f, RIGHT, 520f, WHITE, WHITE) { open(Panel.FIGURES) }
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
            button(canvas, x, y, x + 66, y + 88, GROUND, if (element == choice) WHITE else EDGE) {
                change { element = choice; menu = Menu.NONE }
            }
            drawElement(canvas, choice, x + 33, y + 34, 40f)
            label(canvas, choice?.label ?: "All", x + 33, y + 75, 14f, INK)
        }
    }

    private fun drawElement(
        canvas: Canvas, element: PortalElement?, x: Float, y: Float, size: Float, color: Int = element?.color ?: SOFT,
    ) {
        val bitmap = element?.let(icons::element)
        if (bitmap != null) {
            drawPicture(canvas, bitmap, x, y, size / 2 + 2, 1f)
        } else {
            shape(canvas, PortalShapes.of(element), x, y, size, color)
        }
    }

    private fun drawList(canvas: Canvas, top: Float, bottom: Float) {
        listBounds.set(LEFT - 6, top, RIGHT + 6, bottom)
        val list = visibleFigures()
        val isSorted = panel == Panel.FIGURES && sort != null
        val row = if (isSorted) ROW + CHIP else ROW
        val sections = if (panel == Panel.ITEMS) list.groupBy { Section.of(it) } else mapOf(Section.ITEMS to list)
        var length = 0f
        val starts = sections.mapValues { (section, members) ->
            if (section.heading != null) length += HEADING
            length.also { length += (members.size + 2) / 3 * row }
        }
        maxScroll = (length - (bottom - top)).coerceAtLeast(0f)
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
        for ((section, from) in starts) {
            val y = top + from - HEADING - scroll
            if (section.heading == null || y > bottom) continue
            box(canvas, LEFT, y + 3, RIGHT, y + HEADING - 7, 9f, CARD)
            label(canvas, section.heading, (LEFT + RIGHT) / 2, y + 21, 15f, INK, heavy)
        }
        for ((section, members) in sections) members.forEachIndexed { index, figure ->
            val x = LEFT + (index % 3) * COLUMN + 33
            val start = top + starts.getValue(section) + (index / 3) * row - scroll
            if (start > bottom || start + row < top) return@forEachIndexed
            val y = if (isSorted) start + CHIP else start
            val isUsed = placed.any { it?.path == figure.path } || drag?.figure?.path == figure.path
            val alpha = if (isUsed) 0.38f else 1f
            if (isSorted) chip(canvas, figure, x, start, alpha)
            val isHalf = panel == Panel.SWAPPER
            if (isHalf) {
                canvas.save()
                if (showsBottoms) canvas.clipRect(x - 34, y + 34, x + 34, y + 67) else canvas.clipRect(x - 34, y, x + 34, y + 32)
            }
            drawFigure(canvas, figure, x, y + 33, 33f, alpha)
            if (isHalf) canvas.restore()
            if (!isHalf || showsBottoms) drawBadge(canvas, figure, x, y + 33, 33f, alpha)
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
            val bounds = RectF(x - 35, maxOf(start, top), x + 35, min(start + row, bottom))
            if (bounds.height() > 0) {
                // Only a drag puts a figure on the portal, so that a wrong press does nothing.
                targets += Target(bounds, figure, inList = true) { showHint() }
            }
        }
        canvas.restore()
    }

    private fun drawGameMenu(canvas: Canvas) {
        // Covers what lies under it, so that a press beside the choices only closes the menu.
        targets += Target(RectF(0f, 62f, WIDTH, HEIGHT)) { change { menu = Menu.NONE } }
        box(canvas, 12f, 64f, 262f, 476f, 20f, WHITE)
        box(canvas, 14f, 66f, 260f, 474f, 18f, GROUND)
        (listOf<PortalGame?>(null) + PortalGame.entries).forEachIndexed { index, choice ->
            val y = 72f + index * 57
            val isOn = game == choice
            val color = if (isOn) WHITE else BUTTON
            button(canvas, 22f, y, 252f, y + 52, color, color, radius = 13f) {
                change { game = choice; menu = Menu.NONE }
            }
            label(canvas, choice?.label ?: "All games", 36f, y + 32, 17f, if (isOn) BAR else INK, bold, Paint.Align.LEFT)
        }
    }

    private fun drawDrag(canvas: Canvas) {
        val current = drag ?: return
        disc(canvas, current.x, current.y + 10, 54f, 0x66000000)
        drawFigure(canvas, current.figure, current.x, current.y, 52f, 1f, true)
        if (panel == Panel.FIGURES || current.figure.kind != PortalKind.TOP) {
            drawBadge(canvas, current.figure, current.x, current.y, 52f, 1f)
        }
    }

    private fun disc(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        fill.color = color
        canvas.drawCircle(x, y, radius, fill)
    }

    private fun box(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, radius: Float, color: Int) {
        fill.color = color
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, fill)
    }

    /** A box that goes from one colour at the top to another at the bottom. */
    private fun slope(
        canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, radius: Float, from: Int, to: Int,
    ) {
        val height = bottom - top
        fill.color = INK
        fill.shader = shades.getOrPut(from.toLong() shl 32 or height.toRawBits().toLong()) {
            LinearGradient(0f, 0f, 0f, height, from, to, Shader.TileMode.CLAMP)
        }
        canvas.save()
        canvas.translate(0f, top)
        canvas.drawRoundRect(left, 0f, right, height, radius, radius, fill)
        canvas.restore()
        fill.shader = null
    }

    private fun button(
        canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int, edge: Int,
        radius: Float = 16f, onTap: () -> Unit,
    ) {
        box(canvas, left, top + 3, right, bottom + 3, radius, 0xFF081117.toInt())
        box(canvas, left, top, right, bottom, radius, edge)
        when (color) {
            BUTTON -> slope(canvas, left + 2, top + 2, right - 2, bottom - 2, radius - 2, 0xFF2B5263.toInt(), 0xFF183340.toInt())
            GROUND -> slope(canvas, left + 2, top + 2, right - 2, bottom - 2, radius - 2, 0xFF172F3B.toInt(), 0xFF0D1B23.toInt())
            else -> box(canvas, left + 2, top + 2, right - 2, bottom - 2, radius - 2, color)
        }
        targets += Target(RectF(left, top, right, bottom), onTap = onTap)
    }

    private fun button(
        canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int, edge: Int, onTap: () -> Unit,
    ) = button(canvas, left, top, right, bottom, color, edge, 16f, onTap)

    private fun tab(canvas: Canvas, label: String, x: Float, y: Float, isOn: Boolean, onTap: () -> Unit) {
        button(canvas, x, y, x + 105, y + 50, if (isOn) WHITE else GROUND, if (isOn) WHITE else EDGE, 14f, onTap)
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

    private fun outline(canvas: Canvas, data: String, x: Float, y: Float, size: Float, color: Int, width: Float) {
        canvas.save()
        canvas.translate(x - size / 2, y - size / 2)
        canvas.scale(size / 24, size / 24)
        line.color = color
        line.strokeWidth = width
        canvas.drawPath(shapes.getOrPut(data) { PortalShapes.parse(data) }, line)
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
        refresh()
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
        refresh()
    }

    private fun move(x: Float, y: Float, time: Long) {
        drag?.let {
            it.x = x
            it.y = y
            refresh()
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
        const val HEADING = 36f
        const val CHIP = 25f

        /** The places around the figure, by slot: items at the lower left, adventure packs at the upper left. */
        val BESIDE = mapOf(
            2 to (CENTER_X - 116 to CENTER_Y + 116),
            3 to (CENTER_X + 116 to CENTER_Y + 116),
            4 to (CENTER_X - 116 to CENTER_Y - 112),
        )
        const val SLOP = 8f
        const val HOLD_MILLIS = 350L
        const val REPLACE_MILLIS = 500L
        const val HINT_MILLIS = 1600L
        const val CALM_FRAME_MILLIS = 40L
        const val FOLLOW_MILLIS = 1000L
        
        /** Where a figure can be dropped to make it a favourite. */
        val STAR = RectF(296f, 4f, 364f, 64f)

        /** An upgrade, and what is drawn on it once it has been bought. */
        val DIAMOND = PortalShapes.DIAMOND to PortalShapes.DIAMOND_INSIDE
        val GEM = PortalShapes.GEM to PortalShapes.GEM_FACETS

        const val GROUND = 0xFF10212A.toInt()
        const val DEEP = 0xFF0C1A21.toInt()
        const val BUTTON = 0xFF1D3A47.toInt()
        const val EDGE = 0xFF4A7486.toInt()
        const val CARD = 0xFF0D1B23.toInt()
        const val BAR = 0xFF1F4251.toInt()
        const val DIVIDER = 0xFF54808F.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        const val INK = 0xFFF2F7F5.toInt()
        const val PALE = 0xFFC9DADD.toInt()
        const val SOFT = 0xFFC9DADD.toInt()
        const val FAINT = 0xFFA9C3C9.toInt()
        const val YELLOW = 0xFFFFD23F.toInt()
    }
}
