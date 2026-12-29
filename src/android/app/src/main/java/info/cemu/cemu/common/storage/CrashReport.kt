package info.cemu.cemu.common.storage

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.core.content.edit
import info.cemu.cemu.common.android.context.internalFolder
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Keeps what is known about the last time the app was stopped by a crash or by Android itself.
 * The log is overwritten at every start and never mentions native crashes, so it is of no use for them.
 */
object CrashReport {
    const val FILE_NAME = "crash_report.zip"
    private const val LOG_FILE_NAME = "log.txt"
    private const val PREVIOUS_LOG_FILE_NAME = "log_previous.txt"
    private const val PREFERENCES_NAME = "crash_report"
    private const val KEY_LAST_TIMESTAMP = "last_timestamp"
    private const val MAX_EXITS = 10

    fun file(context: Context): File = context.internalFolder().resolve(FILE_NAME)

    /** Must be called before the emulator opens its log. */
    fun collect(context: Context, cemuRoot: File) {
        // Never let this keep the app from starting
        try {
            val previousLog = cemuRoot.resolve(PREVIOUS_LOG_FILE_NAME)
            val log = cemuRoot.resolve(LOG_FILE_NAME)
            if (log.isFile) {
                previousLog.delete()
                log.renameTo(previousLog)
            }

            val exits = context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(null, 0, MAX_EXITS)
            val lastExit = exits.firstOrNull { it.isUnexpected() } ?: return

            val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            if (lastExit.timestamp <= preferences.getLong(KEY_LAST_TIMESTAMP, 0)) {
                return
            }

            write(file(context), exits, previousLog)
            preferences.edit { putLong(KEY_LAST_TIMESTAMP, lastExit.timestamp) }
        } catch (_: Exception) {
        }
    }

    private fun ApplicationExitInfo.isUnexpected() = when (reason) {
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_SIGNALED,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> true

        ApplicationExitInfo.REASON_EXIT_SELF -> status != 0
        else -> false
    }

    private fun write(target: File, exits: List<ApplicationExitInfo>, previousLog: File) {
        val temporary = File(target.path + ".tmp")
        ZipOutputStream(temporary.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("exits.txt"))
            zip.write(exits.withIndex().joinToString("\n\n") { (i, exit) -> describe(i, exit) }.toByteArray())
            zip.closeEntry()

            if (previousLog.isFile) {
                zip.putNextEntry(ZipEntry("log.txt"))
                previousLog.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }

            exits.forEachIndexed { i, exit ->
                // Text for a hanging app, a tombstone in protobuf format for a native crash (Android 12 and later)
                val trace = try {
                    exit.traceInputStream?.use { it.readBytes() }
                } catch (_: Exception) {
                    null
                } ?: return@forEachIndexed
                val extension = if (exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) "pb" else "txt"
                zip.putNextEntry(ZipEntry("trace_$i.$extension"))
                zip.write(trace)
                zip.closeEntry()
            }
        }
        target.delete()
        temporary.renameTo(target)
    }

    private fun describe(index: Int, exit: ApplicationExitInfo) = """
        #$index ${Instant.ofEpochMilli(exit.timestamp)}
        reason: ${exit.reason}, status: ${exit.status}, importance: ${exit.importance}
        memory: pss ${exit.pss} kB, rss ${exit.rss} kB
        description: ${exit.description}
    """.trimIndent()
}
