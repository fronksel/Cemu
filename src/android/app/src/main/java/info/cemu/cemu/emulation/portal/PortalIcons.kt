package info.cemu.cemu.emulation.portal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Pictures of figures and elements, by name.
 *
 * Own pictures go in [ownFolder], for example "Spyro.png", and always win. The others are downloaded from the
 * Skylanders wiki, only when the user asks for it, and kept in [downloadFolder]. No picture ships with the app.
 */
class PortalIcons(root: File, private val onChanged: () -> Unit) {
    val ownFolder = File(root, "own")
    private val downloadFolder = File(root, "wiki")

    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val bitmaps = HashMap<String, Bitmap?>()

    @Volatile
    private var isClosed = false

    var progress: Pair<Int, Int>? = null
        private set
    var message: String? = null
        private set

    init {
        ownFolder.mkdirs()
        downloadFolder.mkdirs()
    }

    fun figure(figure: PortalFigure): Bitmap? = bitmaps.getOrPut("figure/${figure.fileName}/${figure.name}") {
        figure.iconNames.firstNotNullOfOrNull { findOwn(it) }
            ?: figure.iconNames.firstNotNullOfOrNull { decode(downloaded("$it Icon.png")) }
    }

    fun element(element: PortalElement): Bitmap? = bitmaps.getOrPut("element/${element.name}") {
        findOwn(element.label) ?: decode(downloaded(element.wikiFile))
    }

    private fun findOwn(name: String): Bitmap? =
        OWN_EXTENSIONS.firstNotNullOfOrNull { decode(File(ownFolder, "${safe(name)}.$it")) }

    private fun downloaded(wikiFile: String) = File(downloadFolder, safe(wikiFile))

    private fun missing(wikiFile: String) = File(downloadFolder, safe(wikiFile) + ".missing")

    private fun safe(name: String) = name.replace(Regex("[/\\\\:*?\"<>|]"), "_")

    private fun decode(file: File): Bitmap? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= WANTED_PIXELS) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun isSettled(names: List<String>) =
        names.any { downloaded(it).isFile } || names.all { missing(it).isFile }

    private fun wanted(figures: List<PortalFigure>): List<List<String>> =
        PortalElement.entries.map { listOf(it.wikiFile) } +
            figures.map { figure -> figure.iconNames.map { "$it Icon.png" } }.distinct()

    fun canDownload(figures: List<PortalFigure>) =
        progress == null && figures.isNotEmpty() && wanted(figures).any { !isSettled(it) }

    fun download(figures: List<PortalFigure>) {
        if (progress != null) return
        val jobs = wanted(figures).filter { !isSettled(it) }
        progress = 0 to jobs.size
        message = null
        onChanged()
        executor.execute {
            var failure: String? = null
            for ((index, names) in jobs.withIndex()) {
                if (isClosed) return@execute
                try {
                    for (name in names) {
                        if (downloaded(name).isFile) break
                        if (missing(name).isFile) continue
                        if (fetch(name)) break
                        missing(name).createNewFile()
                    }
                } catch (exception: IOException) {
                    failure = exception.message ?: "No connection"
                }
                main.post {
                    progress = index + 1 to jobs.size
                    onChanged()
                }
                // The site is a free service, and nobody waits on the last second.
                Thread.sleep(PAUSE_MILLIS)
                if (failure != null) break
            }
            main.post {
                progress = null
                message = failure?.let { "Download stopped: $it" }
                bitmaps.clear()
                onChanged()
            }
        }
    }

    /** True if saved, false if the wiki has no such file. Throws if the wiki cannot be reached. */
    private fun fetch(wikiFile: String): Boolean {
        val name = URLEncoder.encode(wikiFile.replace(' ', '_'), "UTF-8").replace("+", "%20")
        val connection = URL("$WIKI$name").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            connection.setRequestProperty("User-Agent", "Cemu-Android-Portal/1.0")
            connection.setRequestProperty("Accept", "image/png,image/webp,image/*")
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return false
            if (status != HttpURLConnection.HTTP_OK) throw IOException("the wiki answered $status")
            val bytes = connection.inputStream.use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0) return false
            val temporary = File(downloadFolder, "download.tmp")
            temporary.writeBytes(bytes)
            return temporary.renameTo(downloaded(wikiFile))
        } finally {
            connection.disconnect()
        }
    }

    fun close() {
        isClosed = true
        executor.shutdown()
    }

    private companion object {
        const val WIKI = "https://skylanders.fandom.com/wiki/Special:FilePath/"
        const val TIMEOUT_MILLIS = 15_000
        const val PAUSE_MILLIS = 150L
        const val WANTED_PIXELS = 312
        val OWN_EXTENSIONS = listOf("png", "webp", "jpg", "jpeg")
    }
}
