package info.cemu.cemu.emulation.portal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The portal itself: a ring of stones around a white whirlpool, that takes the colour of the element and plays
 * an entry when a figure lands on it. Everything that never changes is drawn once, on a bitmap.
 */
class PortalStage(private val centerX: Float, private val centerY: Float) {
    /** Without animation everything is shown as it is in the end. */
    var isStill = false

    /** Seconds since the figure on the portal began to arrive. Below zero while the old one still leaves. */
    val sinceEntry get() = if (isStill) SETTLED else now - start
    val sinceLeaving get() = if (isStill) SETTLED else now - left
    val isBusy get() = !isStill && (parts.isNotEmpty() || sinceEntry < 2f || sinceLeaving < 1f)

    private var now = 10f
    private var lastNanos = 0L
    private var start = -SETTLED
    private var left = -SETTLED
    private var hasFigure = false
    private var hasBurst = true
    private var color = 0
    private var element: PortalElement? = null

    private var seed = 7L
    private val stones: List<Stone>
    private val stars: List<Star>
    private val parts = ArrayList<Part>()
    private var runes: List<Bitmap> = emptyList()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val area = RectF()

    private val ground = glow(340f, 0.12f to 0xFF1F4252.toInt(), 1f to 0xFF0B161D.toInt())
    private val whiteHalo = glow(215f, 0.7f to 0xFFD6E4FF.toInt(), 1f to 0x00D6E4FF)
    private val whiteDish = glow(DISH, 0.07f to WHITE, 0.72f to 0xFFF7FAFF.toInt(), 1f to 0xFFE6EEFA.toInt())
    private val whiteHeart = glow(36f, 0f to WHITE, 1f to 0x00FFFFFF)
    private val shade = glow(DISH, 0.8f to 0x000D1A21, 1f to 0x470D1A21)
    private var groundPicture: Bitmap? = null
    private var halo = whiteHalo
    private var dish = whiteDish
    private var runeGlow = whiteHeart
    private var beam = beamOf(WHITE)

    private val ring by lazy { drawRing() }
    private val darkWhirl by lazy { drawWhirl(0xFFCFDCF0.toInt(), 0xFFDDE7F6.toInt(), whiteDish) }
    private val lightWhirl by lazy { drawWhirl(0x33FFFFFF, 0x24FFFFFF) }

    private class Stone(val angle: Float, val width: Float, val isBig: Boolean, val outer: Float, val inner: Float, val light: Float)
    private class Star(val x: Float, val y: Float, val size: Float, val phase: Float)

    private class Part(
        var x: Float, var y: Float, var vx: Float, var vy: Float, val life: Float, val size: Float,
        var angle: Float, val spin: Float, val pull: Float, val turn: Float,
    ) {
        var age = 0f
    }

    init {
        var angle = -0.15f
        stones = List(24) { index ->
            val isBig = index % 3 == 0
            val width = if (isBig) 0.345f else 0.22f
            val outer = if (isBig) 170 + random() * 4 else 164 + random() * 5
            val inner = if (isBig) 134 + random() * 2 else 136 + random() * 3
            Stone(angle, width, isBig, outer, inner, 0.82f + random() * 0.36f).also { angle += width }
        }
        stars = List(46) { Star(random() * 372, random() * 540, 0.5f + random() * 1.4f, random() * TURN) }
    }

    private fun random(): Float {
        seed = seed * 16807 % 2147483647
        return seed / 2147483647f
    }

    // region What happens

    /** Shows a figure that already stood on the portal. */
    fun show(element: PortalElement?, color: Int) {
        use(element, color)
        hasFigure = true
        hasBurst = true
        start = now - SETTLED
    }

    fun enter(element: PortalElement?, color: Int) {
        val replaces = hasFigure
        if (replaces) left = now
        use(element, color)
        hasFigure = true
        hasBurst = false
        start = now + if (replaces) LEAVE_SECONDS else 0f
    }

    fun leave() {
        if (hasFigure) left = now
        hasFigure = false
        hasBurst = true
    }

    private fun use(element: PortalElement?, color: Int) {
        this.element = element
        if (this.color == color) return
        this.color = color
        halo = glow(230f, 0.52f to color, 1f to (color and 0xFFFFFF))
        dish = glow(
            DISH, 0.14f to mix(color, WHITE, 0.25f), 0.67f to mix(color, NIGHT, 0.5f), 1f to mix(color, NIGHT, 0.74f),
        )
        runeGlow = glow(27f, 0f to color, 1f to (color and 0xFFFFFF))
        runes = RUNES.map { drawRune(PortalShapes.parse(it)) }
        beam = beamOf(color)
    }

    fun advance() {
        val nanos = System.nanoTime()
        val passed = if (lastNanos == 0L) 0f else min(0.05f, (nanos - lastNanos) / 1e9f)
        lastNanos = nanos
        advance(passed)
    }

    fun advance(passed: Float) {
        if (isStill) {
            parts.clear()
            return
        }
        now += passed
        if (!hasBurst && sinceEntry > LANDING) {
            hasBurst = true
            burst()
        }
        parts.removeAll { it.age >= it.life }
        for (part in parts) part.advance(passed)
    }

    private fun Part.advance(passed: Float) {
        age += passed
        vy += pull * passed
        if (turn != 0f) {
            val c = cos(turn * passed)
            val s = sin(turn * passed)
            val before = vx
            vx = before * c - vy * s
            vy = before * s + vy * c
        }
        x += vx * passed
        y += vy * passed
        angle += spin * passed
    }

    private fun burst() {
        val count = when (element) {
            PortalElement.EARTH, PortalElement.TECH -> 12
            PortalElement.LIGHT -> 14
            else -> 18
        }
        repeat(count) {
            val angle = random() * TURN
            val speed = 90 + random() * 210
            var x = centerX + cos(angle) * 30
            var y = centerY + sin(angle) * 30
            var vx = cos(angle) * speed
            var vy = sin(angle) * speed
            var life = 0.7f + random() * 0.8f
            var size = 4 + random() * 6
            var pull = 0f
            var turn = 0f
            when (element) {
                PortalElement.FIRE -> { vy = -60 - random() * 230; vx *= 0.6f; pull = -60f }
                PortalElement.WATER -> { vy -= 130; pull = 520f }
                PortalElement.EARTH -> { vy -= 150; pull = 620f; size = 7 + random() * 9 }
                PortalElement.AIR -> { turn = 3.6f; size = 14 + random() * 16 }
                PortalElement.LIFE -> { pull = 60f; turn = 1.2f; size = 8 + random() * 6; life += 0.5f }
                PortalElement.UNDEAD -> { vx *= 0.5f; vy = -40 - random() * 120; size = 6 + random() * 8; life += 0.4f }
                PortalElement.DARK, PortalElement.KAOS -> {
                    x = centerX + cos(angle) * 170
                    y = centerY + sin(angle) * 170
                    vx *= -0.9f
                    vy *= -0.9f
                    turn = 1.8f
                    size = 6 + random() * 9
                }
                PortalElement.TECH, PortalElement.LIGHT -> Unit
                PortalElement.MAGIC, null -> { turn = -3f; life += 0.3f }
            }
            parts += Part(x, y, vx, vy, life, size, random() * TURN, (random() - 0.5f) * 9, pull, turn)
        }
    }

    // endregion
    // region Drawing

    private val time get() = if (isStill) 0f else now
    private val flash get() = if (hasFigure) step(sinceEntry, 0.25f, 0.36f) * (1 - step(sinceEntry, 0.36f, 0.95f)) else 0f

    /** How far the portal has taken the colour of the element. */
    private val level get() = if (hasFigure) easeOut(step(sinceEntry, 0f, 0.4f)) else 1 - step(sinceLeaving, 0f, 0.4f)

    fun drawGround(canvas: Canvas, width: Float, height: Float) {
        val bitmap = groundPicture ?: paintGround(width, height).also { groundPicture = it }
        area.set(0f, 0f, width, height)
        picture.alpha = 255
        canvas.drawBitmap(bitmap, null, area, picture)
    }

    /** What lies under the figure. [invite] is the colour to show around an empty portal while a figure is dragged. */
    fun drawPortal(canvas: Canvas, invite: Int?) {
        val level = level
        val flash = flash
        val beat = sin(time * 1.6f)
        canvas.save()
        canvas.translate(centerX + sin(time * 90) * 1.5f * flash, centerY + cos(time * 77) * 1.5f * flash)

        paint(whiteHalo, (0.34f + 0.08f * beat) * (1 - level))
        canvas.drawCircle(0f, 0f, 215f, fill)
        paint(halo, (0.35f + 0.08f * sin(time * 2.4f)) * level + flash * 0.3f)
        canvas.drawCircle(0f, 0f, 230f, fill)

        if (level < 1) drawTurned(canvas, darkWhirl, (time * SPIN / PI * 180 % 360).toFloat(), 1f)
        if (level > 0) {
            paint(dish, level)
            canvas.drawCircle(0f, 0f, DISH, fill)
            drawTurned(canvas, lightWhirl, (time * SPIN * 0.6 / PI * 180 % 360).toFloat(), 0.8f * level)
        }
        drawFlecks(canvas, level)
        if (level < 1) {
            paint(whiteHeart, 1 - level)
            canvas.drawCircle(0f, 0f, 36f, fill)
        }

        area.set(-RING, -RING, RING, RING)
        picture.alpha = 255
        canvas.drawBitmap(ring, null, area, picture)

        val edge = if (invite != null && level == 0f) invite else color
        val strength = if (invite != null && level == 0f) 0.75f + 0.25f * sin(time * 6) else 0.7f * level + 0.3f * flash
        if (strength > 0) {
            stroke(edge, strength * 0.25f, 13f)
            canvas.drawCircle(0f, 0f, 137f, line)
            stroke(edge, strength, 5f)
            canvas.drawCircle(0f, 0f, 137f, line)
        }
        drawRunes(canvas, level)
        if (hasFigure) drawLanding(canvas)
        canvas.restore()
    }

    private fun drawTurned(canvas: Canvas, bitmap: Bitmap, degrees: Float, alpha: Float) {
        canvas.save()
        canvas.rotate(degrees)
        area.set(-DISH, -DISH, DISH, DISH)
        picture.alpha = (alpha * 255).toInt()
        canvas.drawBitmap(bitmap, null, area, picture)
        canvas.restore()
    }

    /** Streaks of light that are pulled along the arms to the middle. */
    private fun drawFlecks(canvas: Canvas, level: Float) {
        for (index in 0 until 6) {
            val way = (time * (0.1f + index % 5 * 0.018f) + index * 0.618f) % 1f
            val radius = 118 * (1 - way).pow(1.5f) + 5
            val angle = index * 2.4f + 1.75f * ln(radius / 6) + (time * SPIN % (PI * 2)).toFloat()
            stroke(mix(0xFFA9C0E4.toInt(), WHITE, level), sin(way * PI.toFloat()) * (0.8f - 0.3f * level), 1.6f + radius * 0.018f)
            val x = cos(angle + 0.11f) * radius * 1.07f
            val y = sin(angle + 0.11f) * radius * 1.07f
            canvas.drawLine(cos(angle) * radius, sin(angle) * radius, x, y, line)
            canvas.drawLine(x, y, cos(angle + 0.22f) * radius * 1.13f, sin(angle + 0.22f) * radius * 1.13f, line)
        }
    }

    private fun drawRunes(canvas: Canvas, level: Float) {
        val turn = time * 0.14f + if (hasFigure) easeOut(step(sinceEntry, 0f, 1.2f)) * 1.6f else 1.6f
        runes.forEachIndexed { index, rune ->
            val lit = if (hasFigure) step(sinceEntry, index * 0.03f, index * 0.03f + 0.12f) else level
            if (lit <= 0) return@forEachIndexed
            val angle = index * TURN / runes.size + turn
            canvas.save()
            canvas.translate(cos(angle) * 107, sin(angle) * 107)
            canvas.rotate(angle * 180 / PI.toFloat() + 90)
            area.set(-RUNE, -RUNE, RUNE, RUNE)
            picture.alpha = (255 * lit * (0.9f + 0.1f * sin(time * 2 + index))).toInt()
            canvas.drawBitmap(rune, null, area, picture)
            canvas.restore()
        }
    }

    private fun drawLanding(canvas: Canvas) {
        val t = sinceEntry
        if (t > 0.15f && t < 1.05f) {
            canvas.save()
            canvas.scale(96 * sin(PI.toFloat() * step(t, 0.15f, 1.05f)) + 0.1f, 1f)
            paint(beam, 0.7f)
            canvas.drawRect(-1f, -centerY, 1f, 0f, fill)
            canvas.restore()
        }
        if (t > LANDING && t < 1.2f) {
            for (index in 0..1) {
                val way = easeOut(step(t, LANDING + index * 0.12f, 1.05f + index * 0.12f))
                stroke(if (index == 0) color else WHITE, 1 - way, 6 * (1 - way) + 1)
                canvas.drawCircle(0f, 0f, 70 + way * 130, line)
            }
        }
    }

    /** What flies over the figure. */
    fun drawFront(canvas: Canvas) {
        for (part in parts) draw(canvas, part)
        if (!hasFigure || isStill || sinceEntry < 1) return
        for (index in 0 until 5) {
            val way = (time * 0.22f + index / 5f) % 1f
            val angle = index * 2.4f + time * 0.3f
            plain(color, sin(way * PI.toFloat()) * 0.8f)
            canvas.drawCircle(
                centerX + cos(angle) * (96 + 26 * sin(index.toFloat())), centerY + 110 - way * 230, 2f + index % 3, fill,
            )
        }
    }

    private fun draw(canvas: Canvas, part: Part) {
        val way = part.age / part.life
        val alpha = if (way < 0.15f) way / 0.15f else 1 - step(way, 0.55f, 1f)
        val s = part.size
        val direction = atan2(part.vy, part.vx) * 180 / PI.toFloat()
        val own = part.angle * 180 / PI.toFloat()
        canvas.save()
        canvas.translate(part.x, part.y)
        plain(color, alpha)
        path.reset()
        when (element) {
            PortalElement.FIRE -> {
                val flame = s * (1 - way * 0.7f)
                plain(if (way < 0.35f) 0xFFFFE28A.toInt() else if (way < 0.6f) 0xFFFFA63D.toInt() else color, alpha)
                path.moveTo(0f, -flame * 1.5f)
                path.quadTo(flame, 0f, 0f, flame)
                path.quadTo(-flame, 0f, 0f, -flame * 1.5f)
                canvas.drawPath(path, fill)
            }

            PortalElement.WATER -> {
                canvas.rotate(direction + 90)
                path.moveTo(0f, -s * 1.3f)
                path.quadTo(s * 0.9f, s * 0.3f, 0f, s * 0.8f)
                path.quadTo(-s * 0.9f, s * 0.3f, 0f, -s * 1.3f)
                canvas.drawPath(path, fill)
            }

            PortalElement.EARTH -> {
                canvas.rotate(own)
                polygon(-0.7f * s, -0.4f * s, 0.1f * s, -0.8f * s, 0.8f * s, -0.1f * s, 0.4f * s, 0.7f * s, -0.6f * s, 0.5f * s)
                canvas.drawPath(path, fill)
                plain(0xFF000000.toInt(), alpha * 0.25f)
                polygon(0.8f * s, -0.1f * s, 0.4f * s, 0.7f * s, -0.6f * s, 0.5f * s, 0f, 0f)
                canvas.drawPath(path, fill)
            }

            PortalElement.AIR -> {
                canvas.rotate(direction)
                stroke(color, alpha, 3f)
                area.set(-s, 0f, s, 2 * s)
                canvas.drawArc(area, -126f, 74f, false, line)
            }

            PortalElement.LIFE -> {
                canvas.rotate(own)
                path.moveTo(-s, 0f)
                path.quadTo(0f, -s, s, 0f)
                path.quadTo(0f, s, -s, 0f)
                canvas.drawPath(path, fill)
                stroke(0xFF0A3C14.toInt(), alpha * 0.5f, 1.2f)
                canvas.drawLine(-0.7f * s, 0f, 0.8f * s, 0f, line)
            }

            PortalElement.TECH -> {
                canvas.rotate(own)
                stroke(color, alpha, s * 0.5f)
                canvas.drawCircle(0f, 0f, s * 0.6f, line)
                for (tooth in 0 until 6) {
                    canvas.rotate(60f)
                    canvas.drawRect(-s * 0.2f, -s * 1.15f, s * 0.2f, -s * 0.7f, fill)
                }
            }

            PortalElement.UNDEAD, PortalElement.DARK -> {
                plain(color, alpha * 0.75f)
                canvas.drawCircle(0f, 0f, s, fill)
                plain(0xFF0C101C.toInt(), alpha * 0.5f)
                canvas.drawCircle(0f, 0f, s * 0.55f, fill)
            }

            PortalElement.LIGHT -> {
                canvas.rotate(direction)
                stroke(color, alpha, 3f)
                canvas.drawLine(-s * 3, 0f, s * 1.5f, 0f, line)
            }

            PortalElement.MAGIC, PortalElement.KAOS, null -> {
                canvas.rotate(own)
                for (corner in 0 until 8) {
                    val reach = if (corner % 2 == 1) s * 0.35f else s * 1.2f
                    val angle = corner * TURN / 8
                    if (corner == 0) path.moveTo(reach, 0f) else path.lineTo(cos(angle) * reach, sin(angle) * reach)
                }
                path.close()
                canvas.drawPath(path, fill)
            }
        }
        canvas.restore()
    }

    // endregion
    // region Drawn once

    private fun paintGround(width: Float, height: Float): Bitmap {
        val bitmap = Bitmap.createBitmap(width.toInt() * 2, height.toInt() * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(2f, 2f)
        canvas.translate(centerX, centerY)
        paint(ground, 1f)
        canvas.drawRect(-centerX, -centerY, width - centerX, height - centerY, fill)
        for (star in stars) {
            plain(0xFFD5ECF2.toInt(), 0.25f + 0.3f * star.phase / TURN)
            canvas.drawCircle(star.x - centerX, star.y - centerY, star.size, fill)
        }
        return bitmap
    }

    /** A rune with its glow in the colour of the element. */
    private fun drawRune(rune: Path): Bitmap {
        val bitmap = Bitmap.createBitmap((RUNE * 4).toInt(), (RUNE * 4).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(2f, 2f)
        canvas.translate(RUNE, RUNE)
        paint(runeGlow, 0.9f)
        canvas.drawCircle(0f, 0f, 27f, fill)
        canvas.scale(1.4f, 1.4f)
        canvas.translate(0f, 1.6f)
        plain(0xFF000000.toInt(), 0.6f)
        canvas.drawPath(rune, fill)
        canvas.translate(0f, -1.6f)
        plain(WHITE)
        canvas.drawPath(rune, fill)
        return bitmap
    }

    private fun drawRing(): Bitmap {
        val bitmap = Bitmap.createBitmap((RING * 4).toInt(), (RING * 4).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(2f, 2f)
        canvas.translate(RING, RING)
        paint(shade, 1f)
        canvas.drawCircle(0f, 0f, DISH, fill)
        stroke(OUTLINE, 1f, 26f)
        canvas.drawCircle(0f, 1f, 149f, line)
        seed = 23
        fun jitter(size: Int) = (random() - 0.5f) * size
        for (stone in stones) {
            val end = stone.angle + stone.width
            val parts = if (stone.isBig) 5 else 4
            val outline = Path()
            fun add(angle: Float, radius: Float) {
                val x = cos(angle) * radius
                val y = sin(angle) * radius
                if (angle == stone.angle + 0.012f) outline.moveTo(x, y) else outline.lineTo(x, y)
            }
            for (index in 0..parts) {
                val inset = if (index % parts == 0) 5 else 0
                add(stone.angle + 0.012f + (stone.width - 0.024f) * index / parts, stone.outer - inset + jitter(4))
            }
            add(end - 0.016f, (stone.outer + stone.inner) / 2 + jitter(5))
            for (index in parts downTo 0) {
                val inset = if (index % parts == 0) 3 else 0
                add(stone.angle + 0.018f + (stone.width - 0.036f) * index / parts, stone.inner + inset + jitter(3))
            }
            add(stone.angle + 0.016f, (stone.outer + stone.inner) / 2 + jitter(5))
            outline.close()

            val light = 0.94f + (stone.light - 1) * 0.35f + 0.1f * cos(stone.angle + stone.width / 2 + 2.2f)
            fun tone(color: Int) = mix(0xFF000000.toInt(), color, light.coerceAtMost(1f))
            canvas.save()
            canvas.translate(0f, 5f)
            plain(0xFF050610.toInt(), 0.6f)
            canvas.drawPath(outline, fill)
            canvas.restore()
            plain(tone(if (stone.isBig) 0xFF75868F.toInt() else 0xFF61727D.toInt()))
            canvas.drawPath(outline, fill)
            canvas.save()
            canvas.clipPath(outline)
            stroke(tone(if (stone.isBig) 0xFF98AAB3.toInt() else 0xFF7E909A.toInt()), 1f, 9f)
            canvas.drawCircle(0f, 0f, stone.outer, line)
            stroke(tone(0xFF41505B.toInt()), 1f, 9f)
            canvas.drawCircle(0f, 0f, stone.inner + 2, line)
            canvas.restore()
            stroke(OUTLINE, 1f, 2.6f)
            canvas.drawPath(outline, line)
        }
        return bitmap
    }

    /** Six smooth arms, each with a thin line beside it. */
    private fun drawWhirl(arm: Int, thin: Int, under: Shader? = null): Bitmap {
        val bitmap = Bitmap.createBitmap((DISH * 4).toInt(), (DISH * 4).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(2f, 2f)
        canvas.translate(DISH, DISH)
        if (under != null) {
            paint(under, 1f)
            canvas.drawCircle(0f, 0f, DISH, fill)
        }
        val shape = Path()
        for (index in 0 until 6) {
            fun add(radius: Int, turn: Float, isFirst: Boolean) {
                val angle = index * TURN / 6 + 1.75f * ln(radius / 6f) + turn
                val x = cos(angle) * radius
                val y = sin(angle) * radius
                if (isFirst) shape.moveTo(x, y) else shape.lineTo(x, y)
            }
            shape.reset()
            for (radius in 6..138 step 2) add(radius, 0f, radius == 6)
            for (radius in 138 downTo 6 step 2) add(radius, 0.36f * min(1f, radius / 50f), false)
            shape.close()
            plain(arm)
            canvas.drawPath(shape, fill)
            shape.reset()
            for (radius in 26..136 step 2) add(radius, 0.56f, radius == 26)
            stroke(thin, 1f, 3f)
            canvas.drawPath(shape, line)
        }
        return bitmap
    }

    // endregion
    // region Tools

    private fun polygon(vararg points: Float) {
        path.reset()
        for (index in points.indices step 2) {
            if (index == 0) path.moveTo(points[0], points[1]) else path.lineTo(points[index], points[index + 1])
        }
        path.close()
    }

    /** [alpha] comes on top of that of the colour. */
    private fun plain(color: Int, alpha: Float = 1f) {
        fill.shader = null
        fill.color = color
        fill.alpha = ((color ushr 24) * alpha.coerceIn(0f, 1f)).toInt()
    }

    private fun paint(shader: Shader, alpha: Float) {
        fill.color = WHITE
        fill.shader = shader
        fill.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
    }

    private fun stroke(color: Int, alpha: Float, width: Float) {
        line.color = color
        line.alpha = ((color ushr 24) * alpha.coerceIn(0f, 1f)).toInt()
        line.strokeWidth = width
    }

    private fun glow(radius: Float, vararg stops: Pair<Float, Int>): Shader = RadialGradient(
        0f, 0f, radius, IntArray(stops.size) { stops[it].second }, FloatArray(stops.size) { stops[it].first },
        Shader.TileMode.CLAMP,
    )

    private fun beamOf(color: Int): Shader = LinearGradient(
        -1f, 0f, 1f, 0f, intArrayOf(color and 0xFFFFFF, 0xC0FFFFFF.toInt(), color and 0xFFFFFF),
        floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
    )

    // endregion

    companion object {
        const val LEAVE_SECONDS = 0.28f
        private const val LANDING = 0.34f
        private const val SETTLED = 9f
        private const val SPIN = 0.42
        private const val DISH = 139f
        private const val RING = 182f
        private const val RUNE = 28f
        private const val TURN = (PI * 2).toFloat()
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val NIGHT = 0xFF0A1024.toInt()
        private const val OUTLINE = 0xFF0D1A21.toInt()

        fun step(value: Float, from: Float, to: Float) = ((value - from) / (to - from)).coerceIn(0f, 1f)
        fun easeOut(value: Float) = 1 - (1 - value).pow(3)

        /** Goes a little too far, and comes back. */
        fun overshoot(value: Float) = 1 + 2.7f * (value - 1).pow(3) + 1.7f * (value - 1).pow(2)

        fun mix(from: Int, to: Int, part: Float): Int {
            fun channel(shift: Int): Int {
                val a = from ushr shift and 0xFF
                val b = to ushr shift and 0xFF
                return (a + (b - a) * part).toInt() shl shift
            }
            return 0xFF000000.toInt() or channel(16) or channel(8) or channel(0)
        }

        private val RUNES = listOf(
        "M -9 9 L -2 -11 L 1 -9 L -4 8 Z M 3 10 L 10 -4 L 11 1 L 6 11 Z M 3 -10 L 9 -8 L 5 -4 Z",
        "M -10 -6 C -6 6 4 9 11 4 C 6 13 -9 11 -10 -6 Z M -1 -11 L 4 -1 L -2 3 L -4 -3 Z",
        "M 0 -11 L 10 -1 L 6 0 L 0 -6 L -7 1 L -10 -1 Z M -8 5 L 9 3 L 4 7 L -6 9 Z",
        "M -10 -9 L 8 -11 L 2 -6 L -8 -5 Z M 1 -4 L 5 11 L 0 8 L -2 -3 Z M -9 0 L -5 -2 L -7 9 Z",
        "M -2 -11 L 2 -4 L -7 10 L -9 6 Z M 4 -7 L 11 8 L 6 6 L 3 -1 Z M -2 8 L 5 10 L 1 12 Z",
        "M 9 -10 C -3 -9 -9 -1 -6 10 L -2 7 C -4 0 0 -6 9 -10 Z M 3 -1 L 9 1 L 5 11 L 2 7 Z",
        "M -10 -2 L 0 1 L 10 -4 L 4 5 L -4 5 Z M -2 -11 L 3 -10 L 1 -3 Z M -1 7 L 3 7 L 0 12 Z",
        "M -9 -10 L -4 -8 L -5 10 L -8 6 Z M 0 -3 L 10 -9 L 6 -2 L 1 1 Z M 0 4 L 6 3 L 10 11 L 5 9 Z",
        )
    }
}
