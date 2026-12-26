package info.cemu.cemu.emulation.portal

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** What a Skylander has earned, as the game wrote it to its .sky file. It is only read here, never changed. */
data class PortalProgress(
    val experience: Int,
    val gold: Int,
    /** How many of the four upgrades that every Skylander starts with. */
    val basic: Int,
    val path: Path?,
    /** How many of the three upgrades of the chosen [path]. */
    val onPath: Int,
    val hasSoulGem: Boolean,
    val hasWowPow: Boolean,
) {
    enum class Path(val label: String) { TOP("Top Path"), BOTTOM("Bottom Path") }

    val level get() = LEVELS.indexOfLast { experience >= it } + 1

    /** What the next level needs in all, or null at the highest one. */
    val nextLevel get() = LEVELS.getOrNull(level)

    /** How far it is from this level to the next. */
    val towardsNext: Float
        get() {
            val next = nextLevel ?: return 1f
            val from = LEVELS[level - 1]
            return (experience - from).toFloat() / (next - from)
        }

    companion object {
        val NEW = PortalProgress(0, 0, 0, null, 0, hasSoulGem = false, hasWowPow = false)

        /** The most that one can earn in Spyro's Adventure, and in Giants. */
        const val SPYROS_ADVENTURE_LIMIT = 33_000
        const val GIANTS_LIMIT = 96_500

        private const val MAX_GOLD = 65_000
        private const val FILE_SIZE = 1024
        private const val BLOCK = 16
        private const val PHRASE = " Copyright (C) 2010 Activision. All Rights Reserved. "

        /** Experience needed for each level. */
        private val LEVELS = intArrayOf(
            0, 1000, 2200, 3800, 6000, 9000, 13000, 18200, 24800, 33000,
            42700, 53900, 66600, 80800, 96500, 113700, 132400, 152600, 174300, 197500,
        )

        // A game writes to one of two copies in turn, so that the other is still whole when a figure is lifted
        // too early. The blocks in between hold the access rights of the tag.
        private val MAIN = listOf(intArrayOf(0x08, 0x09), intArrayOf(0x24, 0x25))
        private val LATER = listOf(intArrayOf(0x11, 0x12, 0x14, 0x15), intArrayOf(0x2D, 0x2E, 0x30, 0x31))

        /** Null when the file holds something that cannot be read. */
        fun read(file: ByteArray): PortalProgress? {
            if (file.size != FILE_SIZE) return null
            if (MAIN.all { file.isBlank(it[0]) }) return NEW
            val main = file.mainPart() ?: return null
            // Only the games after the first use this part.
            val later = newest(LATER.mapNotNull { blocks ->
                val data = file.decrypt(blocks)
                val sum = checksum(byteArrayOf(6, 1) + data.copyOfRange(2, 64))
                Copy(data[2], data).takeIf { !file.isBlank(blocks[0]) && sum == data.word(0) }
            })

            // Each generation of games counts on from where the one before it stops.
            val first = main.word(0) or (main.byte(2) shl 16)
            var experience = first.coerceAtMost(33_000)
            if (later != null && experience == 33_000) {
                val second = later.word(3).coerceAtMost(63_500)
                experience += second
                if (second == 63_500) {
                    val third = later.word(8).toLong() or (later.word(10).toLong() shl 16)
                    experience += third.coerceAtMost(101_000).toInt()
                }
            }

            val flags = main.word(16)
            fun count(from: Int, to: Int) = (from..to).count { flags shr it and 1 == 1 }
            val path = when {
                flags and 1 == 0 -> null
                flags and 2 == 0 -> Path.TOP
                else -> Path.BOTTOM
            }
            return PortalProgress(
                experience = experience,
                gold = main.word(3).coerceAtMost(MAX_GOLD),
                basic = count(2, 5),
                path = path,
                onPath = if (path == null) 0 else count(6, 8),
                hasSoulGem = count(9, 9) == 1,
                hasWowPow = later != null && later.word(6) and 1 == 1,
            )
        }

        /** The number of the villain in a trap, or 0 when it is empty. */
        fun readVillain(file: ByteArray): Int =
            if (file.size != FILE_SIZE) 0 else file.mainPart()?.byte(16) ?: 0

        private fun ByteArray.mainPart(): ByteArray? = newest(MAIN.mapNotNull { blocks ->
            val data = decrypt(blocks)
            val sum = checksum(data.copyOf(14) + byteArrayOf(5, 0))
            Copy(data[9], data).takeIf { sum == data.word(14) }
        })

        private class Copy(val turn: Byte, val data: ByteArray)

        /** The turn goes from 255 back to 0. */
        private fun newest(copies: List<Copy>): ByteArray? =
            copies.reduceOrNull { a, b -> if ((b.turn - a.turn).toByte() > 0) b else a }?.data

        private fun ByteArray.byte(at: Int) = this[at].toInt() and 0xFF
        private fun ByteArray.word(at: Int) = byte(at) or (byte(at + 1) shl 8)
        private fun ByteArray.isBlank(block: Int) = (block * BLOCK until (block + 1) * BLOCK).all { this[it].toInt() == 0 }

        /** Every block has a key of its own, made from the start of the tag and the number of the block. */
        private fun ByteArray.decrypt(blocks: IntArray): ByteArray {
            val result = ByteArray(blocks.size * BLOCK)
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            blocks.forEachIndexed { index, block ->
                if (isBlank(block)) return@forEachIndexed
                val key = MessageDigest.getInstance("MD5").run {
                    update(this@decrypt, 0, 2 * BLOCK)
                    update(block.toByte())
                    digest(PHRASE.toByteArray(Charsets.US_ASCII))
                }
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
                cipher.doFinal(this, block * BLOCK, BLOCK, result, index * BLOCK)
            }
            return result
        }

        private fun checksum(data: ByteArray): Int {
            var sum = 0xFFFF
            for (value in data) {
                sum = sum xor ((value.toInt() and 0xFF) shl 8)
                repeat(8) { sum = (if (sum and 0x8000 != 0) (sum shl 1) xor 0x1021 else sum shl 1) and 0xFFFF }
            }
            return sum
        }
    }
}
