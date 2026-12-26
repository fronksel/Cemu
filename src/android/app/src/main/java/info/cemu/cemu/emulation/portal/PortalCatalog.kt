package info.cemu.cemu.emulation.portal

enum class PortalElement(val label: String, val color: Int, val wikiFile: String) {
    MAGIC("Magic", 0xFFB995FF.toInt(), "MagicSymbolSkylanders.png"),
    TECH("Tech", 0xFFFFA63D.toInt(), "TechSymbolSkylanders.png"),
    WATER("Water", 0xFF4FB3FF.toInt(), "WaterSymbolSkylanders.png"),
    FIRE("Fire", 0xFFFF7557.toInt(), "FireSymbolSkylanders.png"),
    EARTH("Earth", 0xFFD9AB6A.toInt(), "EarthSymbolSkylanders.png"),
    LIFE("Life", 0xFF74D66F.toInt(), "LifeSymbolSkylanders.png"),
    AIR("Air", 0xFFA6E6F2.toInt(), "AirSymbolSkylanders.png"),
    UNDEAD("Undead", 0xFFB3BEDB.toInt(), "UndeadSymbolSkylanders.png"),
    LIGHT("Light", 0xFFFFE98A.toInt(), "LightSymbolSkylanders.png"),
    DARK("Dark", 0xFFA79BE0.toInt(), "DarkSymbolSkylanders.png"),
    KAOS("Kaos", 0xFFFF5FB4.toInt(), "KaosSymbolSkylanders.png"),
}

enum class PortalGame(val label: String, val shortLabel: String) {
    SPYROS_ADVENTURE("Spyro's Adventure", "Spyro's Adv."),
    GIANTS("Giants", "Giants"),
    SWAP_FORCE("Swap Force", "Swap Force"),
    TRAP_TEAM("Trap Team", "Trap Team"),
    SUPERCHARGERS("SuperChargers", "SuperChargers"),
    IMAGINATORS("Imaginators", "Imaginators"),
}

/** [slot] is the fixed place on the portal that a figure of this kind takes. */
enum class PortalKind(val slot: Int) {
    FIGURE(0),
    CRYSTAL(0),
    TOP(0),
    BOTTOM(1),
    ITEM(2),
    TRAP(3),
    VEHICLE(3),

    /** An adventure pack or a race trophy: it opens levels, and can stand beside a magic item. */
    LEVEL(4);

    /** A Skylander, and not something from the Magic Items panel. */
    val isCharacter get() = this == FIGURE || this == TOP || this == BOTTOM
}

const val PORTAL_SLOT_COUNT = 5

data class PortalFigure(
    val path: String,
    val fileName: String,
    /** Name as shown to the user. */
    val name: String,
    /** Names to look an icon up by, best match first. */
    val iconNames: List<String>,
    /** For a later series or a special edition: the names in [iconNames] that are only for that one. */
    val ownNames: List<String> = emptyList(),
    /** What the names of its promotional pictures on the wiki begin with. */
    val promoNames: List<String> = emptyList(),
    /** 2 and up for a later series of the same Skylander. */
    val series: Int? = null,
    val id: Int,
    val variant: Int,
    val kind: PortalKind,
    val element: PortalElement?,
    val game: PortalGame?,
)

object PortalCatalog {
    private const val UNKNOWN = '?'

    // One letter per id. m=magic t=tech w=water f=fire e=earth l=life a=air u=undead i=light d=dark k=Kaos
    private val elementRanges: List<Pair<Int, String>> = listOf(
        0 to "aaaaeeeeffffwwwwmmmtttt" + "mllllm" + "uuuu",
        100 to "aaeeffwwmmttlluu",
        404 to "e",
        416 to "m",
        419 to "t",
        430 to "u",
        450 to "aaaaeeeeffffwwwwmmmmttttlllluuuuiidd",
        502 to "emueafaft",
        514 to "w",
        519 to "t",
        526 to "l",
        540 to "lwmu",
        601 to "weulueafltufeummdmifl" + "awittkawlt",
        1000 to "aaeeffllmmttuuww",
        2000 to "aaeeffllmmttuuww",
        3000 to "aaeeffllmmttuuww",
        3220 to "auwffeeul",
        3231 to "wa?ttidmm?l",
        3400 to "utm",
        3406 to "a",
        3411 to "efatleu",
        3420 to "mfwlfwidl",
    )

    private val trapElements = "mwautfeldik"

    private val elements: Map<Int, Char> = buildMap {
        for ((start, letters) in elementRanges) {
            letters.forEachIndexed { index, letter -> put(start + index, letter) }
        }
        trapElements.forEachIndexed { index, letter -> put(210 + index, letter) }
    }

    /** Spellings in Cemu's own list that differ from the usual ones. */
    private val spellings = listOf(
        "Dino Rang" to "Dino-Rang",
        "Wham Shell" to "Wham-Shell",
        "Drill Seargeant" to "Drill Sergeant",
        "Jet Vac" to "Jet-Vac",
        "Pet Vac" to "Pet-Vac",
        "Eye Brawl" to "Eye-Brawl",
        "Ka Boom" to "Ka-Boom",
        "Lob Star" to "Lob-Star",
        "Bushwack" to "Bushwhack",
        "Cobra Candabra" to "Cobra Cadabra",
        "Flash Wing" to "Flashwing",
        "VVind Up" to "Wind-Up",
        "Wind Up" to "Wind-Up",
        "Eye Small" to "Eye-Small",
    )

    /** Other names that the wiki may use for an item. */
    private val otherNames = mapOf(
        203 to listOf("Ghost Swords"),
        204 to listOf("Time Twister Hourglass", "Time Twister"),
        205 to listOf("Sky-Iron Shield"),
        207 to listOf("Sparx Dragonfly", "Sparx"),
        300 to listOf("Dragon's Peak"),
        3300 to listOf("Sheep Wreck Islands"),
        3303 to listOf("Arkeyan Crossbow (Battle Piece)"),
    )

    fun elementOf(id: Int): PortalElement? = when (elements[id] ?: UNKNOWN) {
        'm' -> PortalElement.MAGIC
        't' -> PortalElement.TECH
        'w' -> PortalElement.WATER
        'f' -> PortalElement.FIRE
        'e' -> PortalElement.EARTH
        'l' -> PortalElement.LIFE
        'a' -> PortalElement.AIR
        'u' -> PortalElement.UNDEAD
        'i' -> PortalElement.LIGHT
        'd' -> PortalElement.DARK
        'k' -> PortalElement.KAOS
        else -> null
    }

    fun kindOf(id: Int): PortalKind = when (id) {
        in 300..399, in 3300..3302, in 3500..3599 -> PortalKind.LEVEL
        in 200..209, in 230..299, in 3200..3219, in 3303..3399 -> PortalKind.ITEM
        in 210..229 -> PortalKind.TRAP
        in 670..699 -> PortalKind.CRYSTAL
        in 1000..1999 -> PortalKind.BOTTOM
        in 2000..2999 -> PortalKind.TOP
        in 3220..3299 -> PortalKind.VEHICLE
        else -> PortalKind.FIGURE
    }

    /** The first game that knows the figure: the later of its character's and its toy's game. */
    fun gameOf(id: Int, variant: Int): PortalGame? {
        val base = when (id) {
            in 0..99, in 200..207, in 300..304, in 400..449 -> 0
            in 100..199, 208, 209 -> 1
            in 1000..3219, in 3300..3399 -> 2
            in 210..299, in 305..399, in 450..599 -> 3
            in 3220..3299, in 3400..3599 -> 4
            in 600..699 -> 5
            else -> return null
        }
        val release = (variant shr 12) and 0xF
        return PortalGame.entries[if (release in base..5) release else base]
    }

    fun correctName(name: String): String =
        spellings.fold(name) { result, (from, to) -> result.replace(from, to) }

    private fun plainName(name: String): String =
        name.replace(Regex("\\s*\\((Top|Bottom|Nintendo Only)\\)"), "").trim()

    /**
     * [names] is Cemu's own list, by id and variant. A figure that is not on it keeps the name of its file.
     */
    fun describe(
        path: String,
        fileName: String,
        id: Int,
        variant: Int,
        names: Map<Pair<Int, Int>, String>,
    ): PortalFigure {
        val known = names[id to variant]?.let { plainName(correctName(it)) }
        val character = names[id to 0]?.let { plainName(correctName(it)) }
        val shown = known ?: character ?: fileName
        val withoutSeries = shown
            .removePrefix("Series 2 ").removePrefix("LightCore ").removePrefix("Eon's Elite ")
        val kind = kindOf(id)
        val series = if (kind == PortalKind.FIGURE) seriesOf(id, variant, names) else null
        val isEdition = kind.isCharacter && (series != null || known != null && known != character && variant and 0xFF != 0)
        val short = character ?: withoutSeries
        return PortalFigure(
            path = path,
            fileName = fileName,
            name = shown,
            iconNames = (listOfNotNull(fileName, shown, withoutSeries, character) + otherNames[id].orEmpty()).distinct(),
            id = id,
            variant = variant,
            ownNames = if (isEdition) listOf(fileName, shown).distinct() - short else emptyList(),
            promoNames = if (!isEdition) emptyList() else listOfNotNull(
                series?.let { "Series $it $short" },
                shown.takeIf { it != short },
                // The wiki shortens this one, as in L-StealthElf.
                "L-${short.filter { it.isLetterOrDigit() }}".takeIf { shown.startsWith("Legendary ") },
            ).distinct(),
            series = series,
            kind = kind,
            element = elementOf(id),
            game = gameOf(id, variant),
        )
    }

    /** Which series a figure is, from the games in which the same Skylander came out again. Null for the first. */
    private fun seriesOf(id: Int, variant: Int, names: Map<Pair<Int, Int>, String>): Int? {
        fun isLater(code: Int) = code and 0xFF == 0x01 || code and 0xFF == 0x05
        if (!isLater(variant)) return null
        val releases = names.keys.filter { it.first == id && isLater(it.second) }.map { it.second shr 12 } + (variant shr 12)
        return releases.distinct().sorted().indexOf(variant shr 12) + 2
    }

    /** Reads id and variant from the start of a .sky file, or null if it is too short to be one. */
    fun readIdentity(header: ByteArray): Pair<Int, Int>? {
        if (header.size < HEADER_SIZE) return null
        fun word(at: Int) = (header[at].toInt() and 0xFF) or ((header[at + 1].toInt() and 0xFF) shl 8)
        return word(0x10) to word(0x1C)
    }

    const val HEADER_SIZE = 0x20
}
