package info.cemu.cemu.emulation.portal

/** What a figure is good at, shown as a small sign at the lower right of its picture. */
enum class PortalSymbol(val wikiFile: String, val isHexagon: Boolean = false) {
    // How the bottom half of a swapper moves.
    BOUNCE("Bounce symbol.png", true),
    CLIMB("Climb symbol.png", true),
    DIG("Dig symbol.png", true),
    ROCKET("Rocket symbol.png", true),
    SNEAK("Sneak symbol.png", true),
    SPEED("Speed symbol.png", true),
    SPIN("Spin symbol.png", true),
    TELEPORT("Teleport symbol.png", true),

    // Where a vehicle goes.
    LAND("Land Symbol.png"),
    SEA("Sea Symbol.png"),
    SKY("Sky Symbol.png"),

    // The battle class of a Sensei.
    BAZOOKER("Bazooker symbol.png"),
    BOWSLINGER("Bowslinger symbol.png"),
    BRAWLER("Brawler symbol.png"),
    KNIGHT("Knight symbol.png"),
    NINJA("Ninja symbol.png"),
    QUICKSHOT("Quickshot symbol.png"),
    SENTINEL("Sentinel symbol.png"),
    SMASHER("Smasher symbol.png"),
    SORCERER("Sorcerer symbol.png"),
    SWASHBUCKLER("Swashbuckler symbol.png"),
    KAOS("Kaos symbol.png");

    companion object {
        /** Boom Jet, Free Ranger, Rubble Rouser, Doom Stone, and so on, in the order of their ids. */
        private val moves = listOf(
            ROCKET, SPIN, DIG, SPIN, ROCKET, BOUNCE, SNEAK, DIG,
            TELEPORT, SNEAK, SPEED, CLIMB, TELEPORT, BOUNCE, SPEED, CLIMB,
        )

        private val terrains = mapOf(
            LAND to listOf(3221, 3223, 3224, 3225, 3226, 3227, 3234, 3235, 3240),
            SEA to listOf(3222, 3231, 3237, 3238, 3239),
            SKY to listOf(3220, 3228, 3232, 3233, 3236, 3241),
        )

        /** From King Pen, who is 601, up to Dr. Neo Cortex. */
        private val classes = listOf(
            BRAWLER, SMASHER, SMASHER, NINJA, SORCERER, SENTINEL, BRAWLER, SENTINEL, KNIGHT, QUICKSHOT,
            SENTINEL, NINJA, SORCERER, BOWSLINGER, SMASHER, SORCERER, NINJA, BOWSLINGER, SWASHBUCKLER, BAZOOKER,
            BAZOOKER, SWASHBUCKLER, BRAWLER, KNIGHT, BOWSLINGER, SWASHBUCKLER, KAOS, KNIGHT, QUICKSHOT, BRAWLER,
            SORCERER,
        )

        /** A trophy of SuperChargers is shown as the sign of what it is for. */
        fun ofTrophy(id: Int): PortalSymbol? = when (id) {
            3500 -> SKY
            3501 -> LAND
            3502 -> SEA
            3503 -> KAOS
            else -> null
        }

        /** Of the top half of a swapper this is the sign of the bottom half that it was sold with. */
        fun of(id: Int): PortalSymbol? = when (id) {
            in 601..631 -> classes[id - 601]
            in 1000..1015 -> moves[id - 1000]
            in 2000..2015 -> moves[id - 2000]
            else -> terrains.entries.firstOrNull { id in it.value }?.key
        }
    }
}

/** The villains that a trap can hold, by the number that the game gives them. Nobody has number 0. */
object PortalVillains {
    private val names = listOf(
        "Chompy Mage", "Dr. Krankcase", "Wolfgang", "Chef Pepper Jack", "Nightshade", "Luminous", "Golden Queen",
        "Dreamcatcher", "Gulper", "Kaos", "Cuckoo Clocker", "Buzzer Beak", "Shield Shredder", "Cross Crow",
        "Bone Chompy", "Brawl & Chain", "Bomb Shell", "Masker Mind", "Chill Bill", "Sheep Creep", "Shrednaught",
        "Chomp Chest", "Broccoli Guy", "Rage Mage", "Lob Goblin", "Chompy", "Fisticuffs", "Trolling Thunder",
        "Hood Sickle", "Bruiser Cruiser", "Brawlrus", "Tussle Sprout", "Krankenstein", "Scrap Shooter",
        "Slobber Trap", "Grinnade", "Bad Juju", "Blaster-Tron", "Tae Kwon Crow", "Pain-Yatta", "Smoke Scream",
        "Eye Five", "Grave Clobber", "Threatpack", "Mab Lobs", "Eye Scream",
    )

    val files = names.map(::fileOf)

    fun nameOf(number: Int): String? = names.getOrNull(number - 1)

    fun fileOf(name: String) = "$name Villain Icon.png"
}
