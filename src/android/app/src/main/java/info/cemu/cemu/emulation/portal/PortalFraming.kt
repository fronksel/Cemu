package info.cemu.cemu.emulation.portal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A picture cut to a circle, that fills its square bitmap. [isRound] is true if it was a round icon already. */
class PortalPicture(val bitmap: Bitmap, val isRound: Boolean, val fills: Boolean = true)

/**
 * Finds what matters in a picture and puts that in a circle: empty or black space around it is cut off, a photo
 * fills the whole circle, and a loose figure on an empty background is shown whole.
 */
object PortalFraming {
    /** The circle to cut out, in parts of the width and height of the picture. */
    class Frame(val x: Float, val y: Float, val radius: Float, val background: Int, val isRound: Boolean)

    private const val SAMPLE = 96
    private const val TOLERANCE = 34

    /** A background may change slowly from one place to the next, up to a limit. */
    private const val GRADUAL = 10
    private const val GRADUAL_LIMIT = 90

    /** A difference that nobody sees. */
    private const val FLAT = 5

    fun round(source: Bitmap, size: Int) = cutOut(source, size, find(source))

    /** The middle of a photo that is known to fill its whole picture. */
    fun photo(source: Bitmap, size: Int) =
        cutOut(source, size, cover(Box(0, 0, source.width, source.height), 1f, 1f))

    /** The middle of an icon that is made for a circle. */
    fun fill(source: Bitmap, size: Int) = cutOut(
        source, size, Frame(source.width / 2f, source.height / 2f, min(source.width, source.height) / 2f, 0, true),
    )

    /** A sign on a small badge. The round ones are black on nothing, so those get white paper. */
    fun sign(source: Bitmap, size: Int, isHexagon: Boolean) = cutOut(
        source, size,
        Frame(
            source.width / 2f, source.height / 2f,
            if (isHexagon) max(source.width, source.height) / 2f * 1.02f else min(source.width, source.height) / 2f,
            if (isHexagon) 0 else 0xFFFFFFFF.toInt(), true,
        ),
    )

    /** All of a picture. */
    fun whole(source: Bitmap, size: Int) = cutOut(
        source, size, Frame(source.width / 2f, source.height / 2f, max(source.width, source.height) / 1.75f, 0, false),
    ).let { PortalPicture(it.bitmap, false, false) }

    private fun cutOut(source: Bitmap, size: Int, frame: Frame): PortalPicture {
        val result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(frame.background)
        val factor = size / 2f / frame.radius
        val left = size / 2f - frame.x * factor
        val top = size / 2f - frame.y * factor
        canvas.drawBitmap(
            source, null, RectF(left, top, left + source.width * factor, top + source.height * factor),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
        cut(result, size)
        return PortalPicture(result, frame.isRound)
    }

    /** Makes everything outside the circle transparent, with a smooth edge. */
    private fun cut(bitmap: Bitmap, size: Int) {
        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
        val middle = (size - 1) / 2f
        for (y in 0 until size) for (x in 0 until size) {
            val inside = (size / 2f - hypot(x - middle, y - middle)).coerceIn(0f, 1f)
            if (inside >= 1f) continue
            val pixel = pixels[y * size + x]
            pixels[y * size + x] = (((pixel ushr 24) * inside).toInt() shl 24) or (pixel and 0xFFFFFF)
        }
        bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
    }

    fun find(source: Bitmap): Frame {
        val factor = min(1f, SAMPLE / max(source.width, source.height).toFloat())
        val width = max(1, (source.width * factor).roundToInt())
        val height = max(1, (source.height * factor).roundToInt())
        val small = Bitmap.createScaledBitmap(source, width, height, true)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        val scaleX = source.width / width.toFloat()
        val scaleY = source.height / height.toFloat()
        var box = Box(0, 0, width, height)
        // A picture can have more than one border, such as empty space around black space.
        repeat(3) {
            val seen = look(pixels, width, box) ?: return cover(box, scaleX, scaleY)
            val content = seen.content
            if (seen.fill > 0.93f) {
                if (content == box) return cover(box, scaleX, scaleY)
                box = content
                return@repeat
            }
            val squareness = min(content.width, content.height) / max(content.width, content.height).toFloat()
            if (squareness > 0.88f && seen.circleFill > 0.95f) {
                // Round, or square with rounded corners. A little smaller, so that no edge remains.
                val radius = min(content.width * scaleX, content.height * scaleY) / 2 * 0.97f
                return Frame(
                    content.centerX * scaleX, content.centerY * scaleY, radius, seen.background,
                    seen.fill < 0.86f && (seen.isClear || seen.isFlat),
                )
            }
            // Something dark or light only touches the corners of a photo.
            if (seen.emptyEdge < 0.6f) return cover(content, scaleX, scaleY)
            // A picture with straight sides, but with rounded corners, or with something sticking out.
            seen.straight?.let { straight ->
                if (straight == box) return cover(box, scaleX, scaleY)
                box = straight
                return@repeat
            }
            // A photo that shows only a part of the thing.
            if (!seen.isClear && seen.isCutOff) return cover(box, scaleX, scaleY)
            val radius = seen.reach * max(scaleX, scaleY) * 1.04f
            val x = content.centerX * scaleX
            val y = content.centerY * scaleY
            if (seen.isClear || seen.isFlat) return Frame(x, y, radius, seen.background, false)
            // The edge of such a photo would be visible, so the circle stays inside it.
            val inside = min(radius, min(box.width * scaleX, box.height * scaleY) / 2 * 0.98f)
            return Frame(
                x.coerceIn(box.left * scaleX + inside, box.right * scaleX - inside),
                y.coerceIn(box.top * scaleY + inside, box.bottom * scaleY - inside), inside, 0, false,
            )
        }
        return cover(box, scaleX, scaleY)
    }

    /** The largest circle in the box. Of something tall the upper part is shown, where the head is. */
    private fun cover(box: Box, scaleX: Float, scaleY: Float): Frame {
        val width = box.width * scaleX
        val height = box.height * scaleY
        val radius = min(width, height) / 2
        val y = box.top * scaleY + radius + (height - 2 * radius) * 0.12f
        return Frame(box.left * scaleX + width / 2, y, radius * 0.96f, 0, false)
    }

    private data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val centerX get() = (left + right) / 2f
        val centerY get() = (top + bottom) / 2f
    }

    /**
     * [fill] is how much of the content's box is content, [circleFill] the same for the circle in that box,
     * [reach] how far the content goes from its middle, [emptyEdge] how much of the outer edge is background.
     */
    private class Seen(
        val content: Box, val fill: Float, val circleFill: Float, val reach: Float, val emptyEdge: Float, val background: Int,
        val isClear: Boolean, val isFlat: Boolean, val straight: Box?, val isCutOff: Boolean,
    )

    /** Null if the corners do not show one and the same background. */
    private fun look(pixels: IntArray, stride: Int, box: Box): Seen? {
        val corners = listOf(
            pixels[box.top * stride + box.left], pixels[box.top * stride + box.right - 1],
            pixels[(box.bottom - 1) * stride + box.left], pixels[(box.bottom - 1) * stride + box.right - 1],
        )
        val background = corners.firstOrNull { corner -> corners.count { isSame(it, corner) } >= 3 } ?: return null

        // Only what is connected to the edge is background, not a dark spot in the picture.
        val isEmpty = BooleanArray(pixels.size)
        val queue = ArrayDeque<Int>()
        fun visit(x: Int, y: Int, from: Int = background) {
            if (x < box.left || x >= box.right || y < box.top || y >= box.bottom) return
            val at = y * stride + x
            if (isEmpty[at]) return
            val isGradual = isNear(pixels[at], from, GRADUAL) && isNear(pixels[at], background, GRADUAL_LIMIT)
            if (!isGradual && !isSame(pixels[at], background)) return
            isEmpty[at] = true
            queue += at
        }
        var emptyEdge = 0
        for (x in box.left until box.right) { visit(x, box.top); visit(x, box.bottom - 1) }
        for (y in box.top until box.bottom) { visit(box.left, y); visit(box.right - 1, y) }
        while (queue.isNotEmpty()) {
            val at = queue.removeFirst()
            val x = at % stride
            val y = at / stride
            val from = pixels[at]
            visit(x - 1, y, from); visit(x + 1, y, from); visit(x, y - 1, from); visit(x, y + 1, from)
        }
        for (x in box.left until box.right) {
            if (isEmpty[box.top * stride + x]) emptyEdge++
            if (isEmpty[(box.bottom - 1) * stride + x]) emptyEdge++
        }
        for (y in box.top until box.bottom) {
            if (isEmpty[y * stride + box.left]) emptyEdge++
            if (isEmpty[y * stride + box.right - 1]) emptyEdge++
        }

        // A single stray pixel is not content.
        val columns = (box.left until box.right).filter { x ->
            (box.top until box.bottom).count { !isEmpty[it * stride + x] } >= 2
        }
        val rows = (box.top until box.bottom).filter { y ->
            (box.left until box.right).count { !isEmpty[y * stride + it] } >= 2
        }
        if (columns.size < 4 || rows.size < 4) return null
        val content = Box(columns.first(), rows.first(), columns.last() + 1, rows.last() + 1)

        var filled = 0
        var inCircle = 0
        var filledInCircle = 0
        var reach = 0f
        for (y in content.top until content.bottom) for (x in content.left until content.right) {
            val dx = x + 0.5f - content.centerX
            val dy = y + 0.5f - content.centerY
            val isFilled = !isEmpty[y * stride + x]
            val isInCircle = hypot(dx / content.width, dy / content.height) < 0.47f
            if (isInCircle) inCircle++
            if (!isFilled) continue
            filled++
            if (isInCircle) filledInCircle++
            reach = max(reach, hypot(dx, dy))
        }
        val isClear = background ushr 24 < 128
        val isFlat = (box.left until box.right).all { x ->
            listOf(box.top, box.bottom - 1).all { !isEmpty[it * stride + x] || isNear(pixels[it * stride + x], background, FLAT) }
        } && (box.top until box.bottom).all { y ->
            listOf(box.left, box.right - 1).all { !isEmpty[y * stride + it] || isNear(pixels[y * stride + it], background, FLAT) }
        }
        val sides = listOf(
            (columns.first() == box.left) to rows.count { !isEmpty[it * stride + box.left] } / box.height.toFloat(),
            (columns.last() == box.right - 1) to rows.count { !isEmpty[it * stride + box.right - 1] } / box.height.toFloat(),
            (rows.first() == box.top) to columns.count { !isEmpty[box.top * stride + it] } / box.width.toFloat(),
            (rows.last() == box.bottom - 1) to columns.count { !isEmpty[(box.bottom - 1) * stride + it] } / box.width.toFloat(),
        )
        return Seen(
            content, filled / (content.width * content.height).toFloat(), filledInCircle / inCircle.toFloat(), reach,
            emptyEdge / (2f * (box.width + box.height)),
            if (isClear) 0 else background,
            isClear,
            isFlat,
            straightSides(isEmpty, stride, content),
            sides.any { (touches, part) -> touches && part > 0.12f },
        )
    }

    /** The rectangle that the content's straight sides make, or null if it is not a picture with such sides. */
    private fun straightSides(isEmpty: BooleanArray, stride: Int, content: Box): Box? {
        val columns = content.left until content.right
        val rows = content.top until content.bottom
        /** The most common place where the content begins, and how much of the side is there. */
        fun side(places: List<Int>): Pair<Int, Float> {
            val best = places.distinct().maxBy { place -> places.count { abs(it - place) <= 1 } }
            return best to places.count { abs(it - best) <= 1 } / places.size.toFloat()
        }
        val left = side(rows.mapNotNull { y -> columns.firstOrNull { !isEmpty[y * stride + it] } })
        val right = side(rows.mapNotNull { y -> columns.lastOrNull { !isEmpty[y * stride + it] } })
        val top = side(columns.mapNotNull { x -> rows.firstOrNull { !isEmpty[it * stride + x] } })
        val bottom = side(columns.mapNotNull { x -> rows.lastOrNull { !isEmpty[it * stride + x] } })
        val parts = listOf(left, right, top, bottom).map { it.second }
        if (parts.any { it < 0.5f } && parts.count { it > 0.72f } < 3) return null
        val box = Box(left.first, top.first, right.first + 1, bottom.first + 1)
        return box.takeIf { it.width > content.width / 2 && it.height > content.height / 2 }
    }

    private fun isNear(a: Int, b: Int, tolerance: Int) = a ushr 24 >= 128 && b ushr 24 >= 128 &&
        abs((a shr 16 and 255) - (b shr 16 and 255)) <= tolerance &&
        abs((a shr 8 and 255) - (b shr 8 and 255)) <= tolerance && abs((a and 255) - (b and 255)) <= tolerance

    private fun isSame(a: Int, b: Int): Boolean {
        val isClearA = a ushr 24 < 128
        val isClearB = b ushr 24 < 128
        if (isClearA || isClearB) return isClearA == isClearB
        return abs((a shr 16 and 255) - (b shr 16 and 255)) <= TOLERANCE &&
            abs((a shr 8 and 255) - (b shr 8 and 255)) <= TOLERANCE && abs((a and 255) - (b and 255)) <= TOLERANCE
    }
}
