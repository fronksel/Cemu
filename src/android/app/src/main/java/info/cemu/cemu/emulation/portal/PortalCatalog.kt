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
    /** The wiki's own name for the best picture, when that cannot be made from the figure's name. */
    val pictureFile: String? = null,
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

    /** Promotional pictures that the wiki keeps under names without any system, as on the tabs of its pages. */
    private val promoFiles = mapOf(
        "Series 2 Sonic Boom" to "Sonic Boom Series 2.jpg",
        "Series 2 Lightning Rod" to "Lightning Rod Series 2.jpg",
        "Series 2 Prism Break" to "LightCore Prism Break promo.jpg",
        "Series 2 Zap" to "S2 Zap.jpg",
        "Series 2 Slam Bam" to "SlambamGiantsArtwork.png",
        "Series 2 Drobot" to "Series2drobot.jpg",
        "Series 2 Drill Sergeant" to "Drill Sergeant Series 2.jpg",
        "Series 2 Stump Smash" to "Series Stump Smash Promo.jpg",
        "Series 2 Hex" to "Hex Series 2.jpg",
        "Series 2 Chop Chop" to "Series 2 Chop Chop.jpg",
        "Twin Blade Chop Chop" to "Chop Chops3.png",
        "Knockout Terrafin" to "Knockout Terrafin Promo Art.jpg",
        "Lava Barf Eruptor" to "Lavabarferuptor.jpg",
        "Volcanic Eruptor" to "Volcanic Eruptor.png",
        "Thorn Horn Camo" to "Thorn Horn Camo.png",
        "Tidal Wave Gill Grunt" to "S3 Gill Grunt Promo.jpg",
        "Big Bang Trigger Happy" to "Bigbangartwork.jpg",
        "Mega Ram Spyro" to "Megaramspyroart.jpg",
        "Dark Mega Ram Spyro" to "S3 Dark Spyro.jpg",
        "Full Blast Jet-Vac" to "S3 JetVac Promo.jpg",
        "Fizzy Frenzy Pop Fizz" to "S3 Pop Fizz.jpg",
        "Super Gulp Pop Fizz" to "Popfizzart.jpg",
        "Love Potion Pop Fizz" to "LPPopFizz.png",
        "Heavy Duty Sprocket" to "HDSprocket.jpeg",
        "Polar Whirlwind" to "Polar Whirlwind1.jpg",
        "Royal Double Trouble" to "Royal Double Trouble .png",
        "Dark Stealth Elf" to "Dark S3 Stealth Elf.jpg",
        "Gnarly Tree Rex" to "GnarlyTreeRexPromo.jpg",
        "LightCore Warnado" to "Lightcorewarnado.jpg",
        "LightCore Flashwing" to "Lightcoreflash.jpg",
        "LightCore Prism Break" to "Lightcore Prism Break.png",
        "LightCore Wham-Shell" to "LC Wham-Shell Promo.jpg",
        "LightCore Pop Fizz" to "Pop Fizz (LightCore).png",
        "LightCore Smolderdash" to "LC Smolderdash.jpg",
        "LightCore Star Strike" to "Star Strike Art.jpg",
        "LightCore Grim Creeper" to "Lightcore Grim Creeper.png",
        "Eon's Elite Whirlwind" to "EE Whirlwind Promo.jpg",
        "Eon's Elite Terrafin" to "EliteTerraFin illustration.png",
        "Eon's Elite Eruptor" to "Elite Eruptor.png",
        "Eon's Elite Gill Grunt" to "Elite Gill Grunt.png",
        "Eon's Elite Spyro" to "Elitespyro.png",
        "Eon's Elite Trigger Happy" to "Elitetriggerhappy.png",
        "Eon's Elite Stealth Elf" to "EliteStealthElf illustration.png",
        "Eon's Elite Chop Chop" to "Elite Chop Chop Promo.jpg",
        "Dark Spyro" to "300px-Dark-Spyro 01.jpg",
        "Legendary Bash" to "L-Bash.jpg",
        "Legendary Spyro" to "L-Spyro.jpg",
        "Legendary Trigger Happy" to "Legendary Trigger Happy.jpg",
        "Legendary Chop Chop" to "L-Chop Chop.jpg",
        "Legendary Bouncer" to "L-Bouncer.jpg",
        "Legendary Blades" to "Blades Legendary.png",
        "Legendary Jawbreaker" to "JawBreaker Legendary.png",
        "Legendary Bushwhack" to "LegendaryBushwhack.png",
        "Legendary Free Ranger" to "Legendary Free Ranger.png",
        "Legendary Zoo Lou" to "Legendary-zoo-lou.png",
        "Legendary Grim Creeper" to "L-Grim Creeper Promo Art.jpg",
        "Nitro Head Rush" to "MAIN-IMAGE NitroHeadRush.png",
        "Winterfest Lob-Star" to "Winterfest Lob-Star promo.jpg",
        "King Cobra Cadabra" to "Kingcobracadabra.jpg",
        "Dark Food Fight" to "Dark FoodFight Promo.jpg",
        "Power Punch Pet-Vac" to "Power Punch Pet-Vac Promo.jpg",
        "Eggcellent Weeruptor" to "Eggsellent Weeruptor Promo.jpg",
        "Gnarly Barkley" to "GnarlyBarkleyArtwork.png",
        "Nitro Magna Charge" to "Nitro Magna Charge.png",
        "Quick Draw Rattle Shake" to "Quickdraw Rattle Shake.png",
        "Nitro Freeze Blade" to "Nitro Freeze Blade.png",
        "Dark Slobber Tooth" to "Dark Slobber Tooth.jpg",
        "Gear Head Wind-Up" to "Gear Head VVind Up.jpeg",
        "Power Blue Splat" to "PB Splat.jpg",
        "Power Blue Double Dare Trigger Happy" to "PB Double Dare Trigger Happy.jpg",
        "Dark Turbo Charge Donkey Kong" to "Dark Donkey Kong Art.jpg",
        "Dark Hammer Slam Bowser" to "Dark Bowser Art.jpg",
        "Missile-Tow Dive-Clops" to "Missile Toe Dive Clops Promo.jpg",
        "Anchors Away Gill Grunt" to "Anchor.jpg",
        "Eon's Elite Slam Bam" to "Eon's Elite Slam Bam.jpg",
        "Eon's Elite Voodood" to "Eon's Elite Voodood.jpg",
        "Eon's Elite Dino-Rang" to "Eon's Elite Dino-Rang.jpg",
        "Eon's Elite Ghost Roaster" to "Eon's Elite Ghost Roaster.jpg",
        "Eon's Elite Boomer" to "Eon's Elite Boomer.jpg",
        "Eon's Elite Zook" to "Eon's Elite Zook.jpg",
        "Punch Pop Fizz" to "Punch pop fizz.png",
        "Legendary Deja Vu" to "DejaVu Legendary.png",
        "Birthday Bash Big Bubble Pop Fizz" to "Birthday Bash BB Pop Fizz.jpg",
        "Legendary Bone Bash Roller Brawl" to "11849849 1612633442332621 535269205 n.jpg",
        "Deja Vu" to "Déjà Vu Promo.jpg",
        "Dr. Krankcase" to "SI Ilus DrKrankcase HighRes.jpg",
        "Golden Queen" to "Golden Queen Sensei Promo.jpg",
        "Wolfgang" to "Wolfgang Sensei Promo.jpg",
        "Chompy Mage" to "Chompy Mage Sensei Promo.jpg",
        "Bad Juju" to "Bad Juju Artwork.jpg",
        "Hood Sickle" to "Hood Sickle Sensei Promo.jpg",
        "Tae Kwon Crow" to "Tae Kwon Crow Sensei Promo.jpg",
        "Pain-Yatta" to "Pain-Yatta Sensei Promo.jpg",
        "Grave Clobber" to "Grave Clobber Sensei Promo.jpg",
        "Blaster-Tron" to "Blaster-Tron Sensei Promo.jpg",
        "Kaos" to "Kaos Sensei Promo.jpg",
        "Starcast" to "SI Ilus Starcast FINAL.png",
        "Dr. Neo Cortex" to "SI Ilus DrNeoCortex FINAL HiRes.jpg",
        "Crash Bandicoot" to "Crash Bandicoot Imaginators Art.jpg",
        "Wild Storm" to "Wild Storm Artwork.jpg",
        "Ember" to "Emberpromo.jpg",
        "Chopscotch" to "Chopscotch.png",
    )

    /** The name of a swapper made of two halves, such as Hoot Buckler. */
    fun swapperName(top: String, bottom: String): String {
        if (top == bottom) return top
        // An edition comes before the two words of the name, as in Dark Blast Zone.
        return "${top.split(' ').takeLast(2).first()} ${bottom.substringAfterLast(' ')}"
    }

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
        in 300..399, in 3300..3301, in 3500..3599 -> PortalKind.LEVEL
        in 200..209, in 230..299, in 3200..3219, in 3302..3399 -> PortalKind.ITEM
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
            promoNames = if (!kind.isCharacter) emptyList() else listOfNotNull(
                if (isEdition) series?.let { "Series $it $short" } else "Series 1 $short",
                shown,
                series?.let { "S$it $short" },
                // The wiki shortens this one, as in L-StealthElf.
                "L-${short.filter { it.isLetterOrDigit() }}".takeIf { shown.startsWith("Legendary ") },
            ).distinct(),
            pictureFile = when {
                kind.isCharacter -> promoFiles[shown]
                kind == PortalKind.VEHICLE -> vehicleFiles[shown] ?: "${character ?: shown}$NO_PILOT"
                else -> PortalSymbol.ofTrophy(id)?.wikiFile
            },
            kind = kind,
            element = elementOf(id),
            game = gameOf(id, variant),
        )
    }

    /** What the wiki's pictures of vehicles without a driver end with. */
    const val NO_PILOT = " no pilot.jpg"

    /** Pictures without a driver that have another name. */
    private val vehicleFiles = mapOf(
        "Burn Cycle" to "Burn-Cycle no pilot.jpg",
        "Dark Hot Streak" to "Dark Hot Streak.jpg",
        "E3 Hot Streak" to "E3 Hot Streak.png",
        "Golden Hot Streak" to "Golden Hot Streak.jpg",
        "Nitro Stealth Stinger" to "Nitro Stealth Stinger Promo.jpg",
        "Spring Ahead Dive Bomber" to "Spring Ahead Dive Bomber.png",
        "Dark Clown Cruiser" to "Dark Clown Cruiser toy.jpg",
        "Power Blue Gold Rusher" to "PowerBlue Gold Rusher.jpg",
        "Legendary Sun Runner" to "Legendary Sun Runner.png",
        "Dark Sea Shadow" to "Dark Sea Shadow toy.jpg",
        "Power Blue Splatter Splasher" to "Power Blue Splatter Splasher toy.jpg",
        "Nitro Soda Skimmer" to "Nitro Soda Skimmer.png",
        "Dark Barrel Blaster" to "Dark Barrel Blaster.jpg",
    )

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
