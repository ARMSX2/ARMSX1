package com.armsx2.core

import java.util.Locale
import java.security.MessageDigest

/** Pure parsers shared by SAF discovery, launch preparation, and host-side unit tests. */
internal object Ps1SafText {
    private val safeExtension = Regex("^[a-z0-9]{1,8}$")
    private val cueFile = Regex(
        pattern = "(?im)^(\\s*FILE\\s+)(?:\"([^\"\\r\\n]+)\"|([^\\s\\r\\n]+))(\\s+.*)$",
    )

    fun cueReferences(text: String): List<String> = cueFile.findAll(text.removePrefix("\uFEFF")).mapNotNull { match ->
        (match.groups[2]?.value ?: match.groups[3]?.value)?.trim()?.takeIf(String::isNotEmpty)
    }.toList()

    fun rewriteCue(text: String, localNames: List<String>): String {
        var index = 0
        val rewritten = cueFile.replace(text.removePrefix("\uFEFF")) { match ->
            val local = localNames.getOrNull(index++) ?: return@replace match.value
            "${match.groupValues[1]}\"$local\"${match.groupValues[4]}"
        }
        require(index == localNames.size) {
            "CUE reference count changed while preparing the launch"
        }
        return rewritten
    }

    fun playlistEntries(text: String): List<String> = text.removePrefix("\uFEFF").lineSequence()
        .map { it.trim().removeSurrounding("\"") }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .toList()

    fun baseName(reference: String): String =
        reference.replace('\\', '/').substringAfterLast('/').trim()

    fun relativeSegments(reference: String): List<String> {
        val normalized = reference.trim().replace('\\', '/')
        require(!normalized.startsWith('/') && !normalized.contains(':') && !normalized.contains('\u0000')) {
            "Disc references must be relative to the selected folder"
        }
        return normalized.split('/').filter { it.isNotEmpty() && it != "." }
            .also { require(it.isNotEmpty()) { "Empty disc reference" } }
    }

    /*
     * Path-shaped document ids, as the external storage provider gives them for internal storage,
     * SD cards and USB drives: "primary:ROMs/psx/Game.m3u", a volume, a colon and a path. They let
     * a disc reference leave the folder that was picked ("../psx-data/Game (Disc 1).chd") and come
     * back in through another granted folder. Ids that are not shaped like this get no parent.
     */

    /** The folder holding [id] ("primary:ROMs/psx" -> "primary:ROMs" -> "primary:"), or null. */
    fun parentDocumentId(id: String): String? {
        val colon = id.indexOf(':')
        if (colon <= 0 || '/' in id.substring(0, colon)) return null
        val path = id.substring(colon + 1).trimEnd('/')
        if (path.isEmpty()) return null
        return id.substring(0, colon + 1) + path.substringBeforeLast('/', "")
    }

    fun childDocumentId(parent: String, name: String): String =
        if (parent.endsWith(':') || parent.endsWith('/')) parent + name else "$parent/$name"

    /**
     * [id] as it sits in a tree granted at [root], spelled with the grant's own letters so the
     * provider accepts it, or null when the grant does not reach it. Case is ignored as the
     * storage behind these ids ignores it: a playlist may say "PSX-Data" for "psx-data".
     */
    fun insideTree(root: String, id: String): String? = when {
        id.equals(root, ignoreCase = true) -> root
        root.endsWith(':') && id.startsWith(root, ignoreCase = true) -> root + id.substring(root.length)
        id.startsWith("$root/", ignoreCase = true) -> root + id.substring(root.length)
        else -> null
    }

    /**
     * Where a document sits, for matching playlist references across every granted folder at
     * once: "primary:ROMs/psx/Game.m3u" -> "primary:/ROMs/psx/Game.m3u". Null for other ids.
     */
    fun documentLocation(id: String): String? {
        val colon = id.indexOf(':')
        if (colon <= 0 || '/' in id.substring(0, colon)) return null
        return id.substring(0, colon + 1) + "/" + id.substring(colon + 1).trimStart('/')
    }

    /** Native save identities include the basename, not the temporary parent directory.
     *  A shared game.bin/game.chd name makes unrelated single-track discs share their saves.
     *  Keep the granted document URI's full digest in the basename so it survives native's
     *  127-character stem limit and stays the same when a new session directory is created.
     */
    fun launchFileName(documentUri: String, displayName: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(documentUri.toByteArray(Charsets.UTF_8))
        val identity = digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "game-$identity.${extension(displayName).ifBlank { "bin" }}"
    }

    fun extension(name: String): String {
        val candidate = name.substringAfterLast('.', "").lowercase(Locale.US)
        // Provider display names are untrusted input. Only a compact filename extension may be
        // appended to the private descriptor-link name; separators or traversal text must never
        // become part of a path below the launch directory.
        return candidate.takeIf(safeExtension::matches).orEmpty()
    }
}
