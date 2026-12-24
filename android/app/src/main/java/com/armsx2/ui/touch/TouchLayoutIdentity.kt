package com.armsx2.ui.touch

/** One identity order for saving AND reloading. A menu's filename key is not a disc serial. */
internal object TouchLayoutIdentity {
    private val legacyCrcSuffix = Regex("\\s+\\([0-9a-fA-F]{8}\\)$")

    fun resolve(launchSerial: String?, coreSerial: String?, gameKey: String?, menuKey: String?, hint: String? = null): String? =
        sequenceOf(launchSerial, coreSerial, gameKey,
            menuKey?.trim()?.replace(legacyCrcSuffix, ""), hint?.trim()?.replace(legacyCrcSuffix, ""))
            .mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
            .firstOrNull()

    /** The core reports an empty serial, or this placeholder, until it has read the disc. */
    fun coreSerial(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() && it != "00000000" }

    /** Every key a game's touch state may sit under, best first, without blanks or repeats.
     *
     *  A library entry with no serial resolves to its filename while the game boots, because
     *  the core has not read the disc yet; a few moments later the same game resolves to the
     *  disc serial. Saving under one and loading under the other is how a chosen profile went
     *  missing on every relaunch. Saves now go to the primary key AND the launch-time key, and
     *  loads take the first of these that holds anything. */
    fun candidates(vararg keys: String?): List<String> =
        keys.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.distinct()

    /** First candidate with stored state, else the primary one (where a new save will go). */
    fun pick(candidates: List<String>, hasState: (String) -> Boolean): String? =
        candidates.firstOrNull(hasState) ?: candidates.firstOrNull()
}
