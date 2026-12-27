package info.cemu.cemu.emulation.portal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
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
    private val loader = Executors.newSingleThreadExecutor()
    private val pictures = HashMap<String, PortalPicture?>()

    /** Only the few figures on the portal are shown large. */
    private val largePictures = object : LinkedHashMap<String, PortalPicture?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PortalPicture?>?) = size > 12
    }
    private val loading = HashSet<String>()
    private var generation = 0

    /** The last answer of [canDownload], which has to look at many files. */
    private var checked: Pair<List<PortalFigure>, Boolean>? = null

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

    /** Null while there is none, or not yet. */
    fun figure(figure: PortalFigure, isLarge: Boolean = false): PortalPicture? {
        val key = "${figure.fileName}/${figure.name}"
        // The small one is there at once, and stands in until the large one is ready.
        val small = get(pictures, key, SMALL_PIXELS) { findFigure(figure, SMALL_PIXELS) }
        if (!isLarge || small == null) return small
        return get(largePictures, key, LARGE_PIXELS) { findFigure(figure, LARGE_PIXELS) } ?: small
    }

    fun element(element: PortalElement): PortalPicture? = get(pictures, "element/${element.name}", SMALL_PIXELS) {
        (findOwn(element.label) ?: decode(downloaded(element.wikiFile)))?.let { PortalFraming.fill(it, SMALL_PIXELS) }
    }

    fun villain(name: String, isLarge: Boolean = false): PortalPicture? {
        fun find(size: Int) = (findOwn(name) ?: decode(downloaded(PortalVillains.fileOf(name))))
            ?.let { PortalFraming.fill(it, size) }
        val small = get(pictures, "villain/$name", SMALL_PIXELS) { find(SMALL_PIXELS) }
        if (!isLarge || small == null) return small
        return get(largePictures, "villain/$name", LARGE_PIXELS) { find(LARGE_PIXELS) } ?: small
    }

    fun symbol(symbol: PortalSymbol): PortalPicture? = get(pictures, "symbol/${symbol.name}", SMALL_PIXELS) {
        (findOwn(symbol.wikiFile.substringBeforeLast('.')) ?: decode(downloaded(symbol.wikiFile)))
            ?.let { PortalFraming.sign(it, SMALL_PIXELS, symbol.isHexagon) }
    }

    /** The files that can show the figure, best one first. */
    private fun sources(figure: PortalFigure): List<String> {
        val pages = figure.iconNames.map { it + PAGE }
        if (figure.promoNames.isEmpty()) return listOfNotNull(figure.pictureFile) + figure.iconNames.map { it + ICON } + pages
        val promos = figure.promoNames.flatMap { name -> PROMOS.map { name + it } } + (figure.promoNames.first() + FOUND)
        val art = figure.ownNames.ifEmpty { figure.iconNames }.map { it + ART }
        val icons = (figure.ownNames + (figure.iconNames - figure.ownNames.toSet())).map { it + ICON }
        return listOfNotNull(figure.pictureFile) + promos + art + icons + pages
    }

    private fun findFigure(figure: PortalFigure, size: Int): PortalPicture? {
        val name = sources(figure).firstOrNull { downloaded(it).isFile }
        val isArt = figure.promoNames.isNotEmpty() && name != null && !name.endsWith(PAGE) && !name.endsWith(ICON)
        // One's own picture goes first, but that of the plain Skylander not before the art of a special one.
        val special = figure.ownNames.ifEmpty { figure.iconNames }.firstNotNullOfOrNull { findOwn(it) }
        val own = special ?: if (isArt) null else figure.iconNames.firstNotNullOfOrNull { findOwn(it) }
        val source = own ?: name?.let { decode(downloaded(it)) } ?: return null
        return when {
            own == null && name == PortalSymbol.ofTrophy(figure.id)?.wikiFile -> PortalFraming.sign(source, size, false)
            own == null && name != null && name.endsWith(PortalCatalog.NO_PILOT) -> PortalFraming.photo(source, size)
            // The wiki has round icons of the figures, but all kinds of pictures of the rest.
            !figure.kind.isCharacter -> PortalFraming.round(source, size)
            own == null && isArt -> PortalFraming.round(source, size)
            own == null && name != null && name.endsWith(PAGE) -> PortalFraming.whole(source, size)
            else -> PortalFraming.fill(source, size)
        }
    }

    /** Reads and cuts a picture on another thread, so that the screen keeps moving. */
    private fun get(store: MutableMap<String, PortalPicture?>, key: String, size: Int, find: () -> PortalPicture?): PortalPicture? {
        if (key in store) return store[key]
        val job = "$size/$key"
        if (isClosed || !loading.add(job)) return null
        val asked = generation
        loader.execute {
            val picture = if (isClosed) null else find()
            main.post {
                loading -= job
                if (isClosed) return@post
                if (asked == generation) store[key] = picture
                if (picture != null || asked != generation) onChanged()
            }
        }
        return null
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

    /** True if nothing better than what is here can still be asked for. */
    private fun isSettled(names: List<String>): Boolean {
        val next = names.firstOrNull { !missing(it).isFile } ?: return true
        return downloaded(next).isFile
    }

    private fun wanted(figures: List<PortalFigure>): List<List<String>> =
        PortalElement.entries.map { listOf(it.wikiFile) } +
            figures.mapNotNull { PortalSymbol.of(it.id) }.distinct().map { listOf(it.wikiFile) } +
            // A trap can hold another villain at any time.
            (if (figures.any { it.kind == PortalKind.TRAP }) PortalVillains.files.map(::listOf) else emptyList()) +
            figures.map(::sources).distinct()

    fun canDownload(figures: List<PortalFigure>): Boolean {
        if (progress != null || figures.isEmpty()) return false
        checked?.let { (list, answer) -> if (list === figures) return answer }
        return wanted(figures).any { !isSettled(it) }.also { checked = figures to it }
    }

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
                        if (name.endsWith(PAGE)) {
                            if (fetchFromPage(name)) break
                        } else if (name.endsWith(ART)) {
                            if (fetchFromPage(name)) break
                        } else if (name.endsWith(FOUND)) {
                            if (fetchPromo(name)) break
                        } else if (fetch("$FILES${encode(name)}", name)) {
                            break
                        }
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
                checked = null
                message = failure?.let { "Stopped. Tap to try again" }
                failure?.let { Log.w("PortalIcons", "Download stopped: $it") }
                generation++
                pictures.clear()
                largePictures.clear()
                onChanged()
            }
        }
    }

    private fun encode(name: String) =
        URLEncoder.encode(name.replace(' ', '_'), "UTF-8").replace("+", "%20")

    /** The answer, or null if the wiki has no such thing. Throws if the wiki cannot be reached. */
    private fun read(address: String, isOptional: Boolean = false): ByteArray? {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            connection.setRequestProperty("User-Agent", "Cemu-Android-Portal/1.0")
            connection.setRequestProperty("Accept", "image/png,image/webp,image/*,application/json")
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return null
            // A refused extra lookup must not keep the other icons from being downloaded.
            if (isOptional && status in 400..428) return null
            if (status != HttpURLConnection.HTTP_OK) throw IOException("the wiki answered $status")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    /** True if [address] is a picture, that is now saved as [name]. */
    private fun fetch(address: String, name: String): Boolean {
        val bytes = read(address) ?: return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return false
        val temporary = File(downloadFolder, "download.tmp")
        temporary.writeBytes(bytes)
        return temporary.renameTo(downloaded(name))
    }

    /** Saves the picture that belongs to the wiki page with the title in [name]. */
    private fun fetchFromPage(name: String): Boolean {
        val isArt = name.endsWith(ART)
        val title = name.removeSuffix(if (isArt) ART else PAGE)
        val answer = read("$API${encode(title)}", isOptional = true)?.toString(Charsets.UTF_8) ?: return false
        val pictures = if (isArt) PortalWikiAnswer.art(answer, title) else PortalWikiAnswer.pictures(answer, title)
        return pictures.any { picture ->
            fetch(if (picture.startsWith("https://")) picture else "$FILES${encode(picture)}", name)
        }
    }

    /** Saves a promotional picture whose name only begins as expected. */
    private fun fetchPromo(name: String): Boolean {
        val answer = read("$SEARCH${encode(name.removeSuffix(FOUND))}", isOptional = true) ?: return false
        return PortalWikiAnswer.promos(answer.toString(Charsets.UTF_8)).any { fetch("$FILES${encode(it)}", name) }
    }

    fun close() {
        isClosed = true
        loader.shutdownNow()
        executor.shutdown()
    }

    private companion object {
        const val FILES = "https://skylanders.fandom.com/wiki/Special:FilePath/"
        const val API = "https://skylanders.fandom.com/api.php?action=query&format=json&redirects=1" +
            "&prop=pageimages%7Cimages&piprop=thumbnail&pithumbsize=512&imlimit=max&titles="
        const val SEARCH = "https://skylanders.fandom.com/api.php?action=query&format=json" +
            "&list=allimages&ailimit=50&aiprefix="
        const val ICON = " Icon.png"
        const val FOUND = " Found.png"
        const val ART = " Art.png"
        val PROMOS = listOf(" Promo.jpg", " Promo.png")
        const val PAGE = " Page.png"
        const val SMALL_PIXELS = 144
        const val LARGE_PIXELS = 336
        const val TIMEOUT_MILLIS = 15_000
        const val PAUSE_MILLIS = 150L
        const val WANTED_PIXELS = 336
        val OWN_EXTENSIONS = listOf("png", "webp", "jpg", "jpeg")
    }
}

object PortalWikiAnswer {
    private val thumbnail = Regex("\"source\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
    private val file = Regex("\"title\"\\s*:\\s*\"File:((?:[^\"\\\\]|\\\\.)*)\"")
    private val fileName = Regex("\"name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
    private val unicode = Regex("\\\\u([0-9a-fA-F]{4})")

    /** Addresses and file names of pictures of [title] in an answer about its page, best one first. */
    fun pictures(answer: String, title: String): List<String> {
        val wanted = plain(title)
        val files = file.findAll(answer).map { unescape(it.groupValues[1]) }
            .filter { it.substringAfterLast('.').lowercase() in listOf("png", "jpg", "jpeg", "webp") }
            .filter { wanted in plain(it) }.toList()
        val (icons, others) = files.partition { "icon" in it.lowercase() }
        val main = thumbnail.findAll(answer).map { unescape(it.groupValues[1]) }.filter { it.startsWith("https://") }
        return (icons + main + others).distinct().take(3)
    }

    /** The promotional picture on a Skylander's page, or else the main picture of that page. */
    fun art(answer: String, title: String): List<String> {
        val wanted = plain(title)
        val promos = file.findAll(answer).map { unescape(it.groupValues[1]) }
            .filter { it.substringAfterLast('.').lowercase() in listOf("png", "jpg", "jpeg", "webp") }
            .filter { "promo" in it.lowercase() && plain(it).startsWith(wanted) }.toList()
        // A later series leads to the page of the first one, with a picture of that one.
        val main = if ("\"redirects\"" in answer) emptyList() else thumbnail.findAll(answer)
            .map { unescape(it.groupValues[1]) }
            .filter { address -> address.startsWith("https://") && NOT_ART.none { it in address.lowercase() } }.toList()
        return (promos + main).distinct().take(3)
    }

    private val NOT_ART = listOf("icon", "symbol", "logo")

    /** The promotional pictures in an answer to a search for files. */
    fun promos(answer: String): List<String> = fileName.findAll(answer).map { unescape(it.groupValues[1]) }
        .filter { "promo" in it.lowercase() && it.substringAfterLast('.').lowercase() in listOf("png", "jpg", "jpeg", "webp") }
        .distinct().take(3).toList()

    private fun plain(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    private fun unescape(value: String) =
        unicode.replace(value) { it.groupValues[1].toInt(16).toChar().toString() }.replace("\\/", "/").replace("\\\"", "\"")
}
