package info.cemu.cemu.emulation.portal

import android.content.Context
import info.cemu.cemu.nativeinterface.NativeEmulatedUSBDevices
import info.cemu.cemu.nativeinterface.NativeSettings
import java.io.File
import java.io.IOException

/** What the portal screen needs from the emulator. */
interface PortalBackend {
    fun isPortalEmulated(): Boolean
    fun figures(): List<PortalFigure>

    /** What the figure has earned so far, or null if that cannot be read. */
    fun progress(figure: PortalFigure): PortalProgress?

    /** Who is in the trap, or null when it is empty. */
    fun villain(trap: PortalFigure): String?
    fun load(path: String, slot: Int): Boolean
    fun clear(slot: Int)
    fun isOccupied(slot: Int): Boolean
}

object NativePortalBackend : PortalBackend {
    private val names: Map<Pair<Int, Int>, String> by lazy {
        NativeEmulatedUSBDevices.getSkylanderFigures()
            .associate { (it.id.toInt() to it.variant.toInt()) to it.name }
    }

    override fun isPortalEmulated() = NativeSettings.isEmulateSkylanderPortalEnabled()

    override fun figures(): List<PortalFigure> =
        NativeEmulatedUSBDevices.getInstalledSkylanderFigures()
            .mapNotNull { installed ->
                val (id, variant) = readIdentity(installed.path) ?: return@mapNotNull null
                PortalCatalog.describe(installed.path, installed.name, id, variant, names)
            }
            .sortedWith(compareBy({ it.game?.ordinal ?: Int.MAX_VALUE }, { it.element?.ordinal ?: Int.MAX_VALUE }, { it.name }))

    private fun readIdentity(path: String): Pair<Int, Int>? = try {
        File(path).inputStream().use { stream ->
            val header = ByteArray(PortalCatalog.HEADER_SIZE)
            var read = 0
            while (read < header.size) {
                val count = stream.read(header, read, header.size - read)
                if (count < 0) break
                read += count
            }
            if (read == header.size) PortalCatalog.readIdentity(header) else null
        }
    } catch (_: IOException) {
        null
    }

    override fun progress(figure: PortalFigure): PortalProgress? = try {
        PortalProgress.read(File(figure.path).readBytes())
    } catch (_: IOException) {
        null
    }

    override fun villain(trap: PortalFigure): String? = try {
        PortalVillains.nameOf(PortalProgress.readVillain(File(trap.path).readBytes()))
    } catch (_: IOException) {
        null
    }

    override fun load(path: String, slot: Int) =
        NativeEmulatedUSBDevices.loadSkylandersFigure(path, slot)

    override fun clear(slot: Int) = NativeEmulatedUSBDevices.clearSkylandersFigure(slot)

    override fun isOccupied(slot: Int) =
        NativeEmulatedUSBDevices.getSkylandersFigureSlot(slot) != null
}

/** What stands on the portal. Lives as long as the game runs, also while the screen is closed. */
object PortalSession {
    val placed = arrayOfNulls<PortalFigure>(PORTAL_SLOT_COUNT)
}

class PortalPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("skylanders_portal", Context.MODE_PRIVATE)

    var favorites: Set<String>
        get() = preferences.getStringSet(FAVORITES, null)?.toSet() ?: emptySet()
        set(value) = preferences.edit().putStringSet(FAVORITES, value).apply()

    fun wasOpen(gamePath: String): Boolean =
        preferences.getStringSet(OPEN_FOR, null)?.contains(gamePath) ?: false

    fun setOpen(gamePath: String, isOpen: Boolean) {
        val games = preferences.getStringSet(OPEN_FOR, null)?.toSet() ?: emptySet()
        preferences.edit()
            .putStringSet(OPEN_FOR, if (isOpen) games + gamePath else games - gamePath)
            .apply()
    }

    private companion object {
        const val FAVORITES = "favorites"
        const val OPEN_FOR = "open_for"
    }
}
