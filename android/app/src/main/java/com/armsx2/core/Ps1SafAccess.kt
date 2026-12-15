package com.armsx2.core

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * Copies SAF documents through their granted content URI into a private session directory.
 * Native readers can reopen and seek these regular files without broad storage permission.
 * CUE references are rewritten to copied sibling tracks. Session files are removed after
 * runVMThread returns, including failed launches. Original ROMs are never modified.
 */
object Ps1SafAccess {
    private const val MAX_TEXT_BYTES = 512 * 1024
    private const val MAX_PLAYLIST_DEPTH = 4
    private const val SIBLING_LIST_ATTEMPTS = 3
    private const val SIBLING_LIST_RETRY_MS = 200L
    private val sessionIds = AtomicLong()

    class Session internal constructor(
        val launchPath: String,
        private val directory: File? = null,
        val discs: List<Ps1Playlist.Disc> = emptyList(),
    ) : Closeable {
        override fun close() {
            directory?.let { runCatching { it.deleteRecursively() } }
        }
    }

    fun prepare(context: Context, pathOrUri: String, cancelled: () -> Boolean = { false }): Session =
        prepareSession(context, pathOrUri, true, cancelled)

    /** Hash only the boot image; do not enumerate sibling discs for a picker. */
    fun prepareForHash(context: Context, pathOrUri: String): Session =
        prepareSession(context, pathOrUri, false) { false }

    /**
     * Identify a game in a picked folder the way [Ps1DiscId.probe] identifies a file: follow a
     * cue (or a playlist's first disc) to its data track, then read SYSTEM.CNF through the granted
     * document, a few 2 KB sectors at a time. Nothing is staged and nothing native runs. Those two
     * are why these games were left unidentified (a full copy, or a bad image handed to the core,
     * has no place in a library pass), and neither is needed to read a serial. Blocking; never throws.
     */
    fun probeDocument(context: Context, uriString: String): Ps1DiscId.Probe {
        val resolver = context.contentResolver
        val uri = runCatching { Uri.parse(uriString) }.getOrNull()
            ?: return Ps1DiscId.Probe(null, "", "unreadable document URI")
        val name = runCatching { displayName(context, uri) }.getOrDefault("game")
        val targets = try {
            identificationTargets(resolver, uri, name, 0)
        } catch (failure: Exception) {
            return Ps1DiscId.Probe(null, "", "$name: ${failure.javaClass.simpleName}: ${failure.message}")
        }
        if (targets.isEmpty()) {
            return Ps1DiscId.Probe(null, "",
                "$name: no readable data track (compressed container, or the cue names a file that is not there)")
        }
        val trace = StringBuilder()
        for ((target, targetName) in targets) {
            val hit = try {
                val pfd = resolver.openFileDescriptor(target, "r")
                if (pfd == null) {
                    trace.append(targetName).append(": the document provider returned no descriptor\n")
                    null
                } else {
                    ParcelFileDescriptor.AutoCloseInputStream(pfd).use { stream ->
                        val length = pfd.statSize.takeIf { it > 0 }
                            ?: runCatching { stream.channel.size() }.getOrDefault(0L)
                        Ps1DiscId.probeOpenImage(targetName, stream.channel, length, trace)
                    }
                }
            } catch (failure: Exception) {
                trace.append(targetName).append(": open failed (").append(failure.javaClass.simpleName)
                    .append(": ").append(failure.message).append(")\n")
                null
            }
            if (hit != null) return Ps1DiscId.Probe(hit.first, hit.second, trace.toString().trimEnd())
        }
        return Ps1DiscId.Probe(null, "", trace.toString().trimEnd())
    }

    /** The documents that could hold [uri]'s data track, best first, with their display names. */
    private fun identificationTargets(
        resolver: ContentResolver,
        uri: Uri,
        name: String,
        depth: Int,
    ): List<Pair<Uri, String>> {
        if (depth > MAX_PLAYLIST_DEPTH) return emptyList()
        return when (Ps1SafText.extension(name)) {
            "cue" -> {
                val siblings = runCatching { siblingDocuments(resolver, uri) }.getOrDefault(emptyMap())
                val named = Ps1SafText.cueReferences(readSmallText(resolver, uri)).mapNotNull { reference ->
                    runCatching { resolveReference(resolver, uri, reference, siblings) }.getOrNull()
                        ?.let { it to Ps1SafText.baseName(reference) }
                }
                // A renamed dump whose cue names a file that is not there: any image sharing the
                // cue's own stem, as the file-path identifier does.
                named.ifEmpty {
                    val stem = name.substringBeforeLast('.')
                    siblings.filter { (sibling, _) ->
                        Ps1SafText.extension(sibling) in RAW_IMAGE_EXTENSIONS &&
                            sibling.substringBeforeLast('.').equals(stem, ignoreCase = true)
                    }.map { (sibling, document) -> document to sibling }
                }
            }
            "m3u" -> {
                // Disc 1 is the identity the cover and the settings key hang off. Stop at the first
                // disc that resolves even if it cannot be read here: disc 2's serial would be wrong.
                val siblings = runCatching { siblingDocuments(resolver, uri) }.getOrDefault(emptyMap())
                Ps1SafText.playlistEntries(readSmallText(resolver, uri)).firstNotNullOfOrNull { entry ->
                    runCatching { resolveReference(resolver, uri, entry, siblings) }.getOrNull()
                        ?.let { it to Ps1SafText.baseName(entry) }
                }?.let { (disc, discName) -> identificationTargets(resolver, disc, discName, depth + 1) }.orEmpty()
            }
            in RAW_IMAGE_EXTENSIONS, "pbp" -> listOf(uri to name)
            else -> emptyList() // chd/zip/exe: only the core can see inside
        }
    }

    private val RAW_IMAGE_EXTENSIONS = setOf("bin", "iso", "img")
    private val DIRECT_EXTENSIONS = setOf("chd", "pbp", "bin", "iso", "img", "exe")

    private fun prepareSession(context: Context, pathOrUri: String, discoverDiscs: Boolean, cancelled: () -> Boolean): Session {
        if (!pathOrUri.startsWith("content://")) return Session(pathOrUri)

        val uri = Uri.parse(pathOrUri)
        val directName = displayName(context, uri)
        val directExtension = Ps1SafText.extension(directName)
        // PSX Lab opens these single-file images through the granted descriptor with positional
        // reads, so launch them in place. Staging a 300-700 MB PBP into the cache on every launch
        // was the whole load delay on slower storage.
        // A playlist whose boot disc is one of those (a CHD or PBP, often kept in another folder
        // such as psx-data) launches that disc in place as well. Staging it copied the whole image
        // into the cache before every launch of a multi-disc game.
        if (com.armsx2.BuildConfig.PSXLAB_BACKEND && directExtension == "m3u") {
            val resolver = context.contentResolver
            val boot = runCatching {
                Ps1SafText.playlistEntries(readSmallText(resolver, uri)).firstNotNullOfOrNull { entry ->
                    runCatching { resolveReference(resolver, uri, entry) }.getOrNull()
                }?.takeIf { Ps1SafText.extension(displayName(context, it)) in DIRECT_EXTENSIONS }
            }.getOrNull()
            if (boot != null) {
                registerDirectSbi(context, boot.toString(), boot)
                val discs = if (!discoverDiscs) emptyList()
                    else runCatching { playlistDiscs(resolver, uri) }.getOrDefault(emptyList())
                return Session(boot.toString(), discs = discs)
            }
        }
        if (com.armsx2.BuildConfig.PSXLAB_BACKEND && directExtension in DIRECT_EXTENSIONS) {
            registerDirectSbi(context, pathOrUri, uri)
            // A game split into one PBP per disc still offers its sibling discs, as when staged.
            val discs = if (discoverDiscs && directExtension == "pbp") {
                runCatching { discsForImage(context.contentResolver, uri, directName) }.getOrDefault(emptyList())
            } else emptyList()
            return Session(pathOrUri, discs = discs)
        }
        val root = File(
            context.cacheDir,
            "saf-launch/${android.os.SystemClock.elapsedRealtimeNanos()}-${sessionIds.incrementAndGet()}",
        )
        if (!root.mkdirs() && !root.isDirectory) {
            throw IOException("Unable to create the private SAF launch directory")
        }

        return try {
            if (cancelled()) throw IOException("Game preparation cancelled")
            val name = displayName(context, uri)
            val discs = if (!discoverDiscs) emptyList() else if (Ps1SafText.extension(name) == "m3u") {
                playlistDiscs(context.contentResolver, uri)
            } else {
                // A single-file grant need not permit sibling listing. Still allow that game.
                runCatching { discsForImage(context.contentResolver, uri, name) }.getOrDefault(emptyList())
            }
            val launch = materialize(context.contentResolver, uri, name, root, 0, discoverDiscs, cancelled)
            Session(launch.absolutePath, root, discs)
        } catch (failure: Throwable) {
            runCatching { root.deleteRecursively() }
            throw failure
        }
    }

    private fun materialize(
        resolver: ContentResolver,
        uri: Uri,
        displayName: String,
        root: File,
        depth: Int,
        includeSbi: Boolean,
        cancelled: () -> Boolean,
    ): File {
        if (cancelled()) throw IOException("Game preparation cancelled")
        if (depth > MAX_PLAYLIST_DEPTH) throw IOException("Nested playlist depth exceeded")
        return when (Ps1SafText.extension(displayName)) {
            "cue" -> materializeCue(resolver, uri, displayName, root, includeSbi, cancelled)
            "m3u" -> materializePlaylist(resolver, uri, root, depth, includeSbi, cancelled)
            else -> copyDocument(resolver, uri, Ps1SafText.launchFileName(uri.toString(), displayName), root, cancelled)
                .also { if (includeSbi) materializeSbi(resolver, uri, displayName, it, cancelled) }
        }
    }

    private fun materializeCue(
        resolver: ContentResolver,
        cueUri: Uri,
        displayName: String,
        root: File,
        includeSbi: Boolean,
        cancelled: () -> Boolean,
    ): File {
        val text = readSmallText(resolver, cueUri)
        val references = Ps1SafText.cueReferences(text)
        if (references.isEmpty()) throw IOException("The selected CUE contains no FILE entries")
        val siblings = siblingDocuments(resolver, cueUri)
        val localNames = ArrayList<String>(references.size)

        references.forEachIndexed { index, reference ->
            val requested = Ps1SafText.baseName(reference)
            val sibling = resolveReference(resolver, cueUri, reference, siblings)
                ?: throw IOException("CUE track is not accessible: $requested")
            val extension = Ps1SafText.extension(requested).ifBlank { "bin" }
            val localName = "track-${index.toString().padStart(2, '0')}.$extension"
            copyDocument(resolver, sibling, localName, root, cancelled)
            localNames += localName
        }

        return File(root, Ps1SafText.launchFileName(cueUri.toString(), "game.cue"))
            .also {
                it.writeText(Ps1SafText.rewriteCue(text, localNames))
                if (includeSbi) materializeSbi(resolver, cueUri, displayName, it, cancelled, siblings)
            }
    }

    /** Nothing is copied for an image launched in place, so hand PSX Lab its SBI (LibCrypt PAL discs) directly. */
    private fun registerDirectSbi(context: Context, launchPath: String, uri: Uri) {
        runCatching { directSbi(context, uri, displayName(context, uri)) }
            .onFailure { println("@@ARMSX_SBI_SKIPPED@@ ${it.message}") }
            .getOrNull()?.forEach { (disc, sbi) ->
                kr.co.iefriends.pcsx2.NativeApp.registerDiscSubchannel(launchPath, disc, sbi)
            }
    }

    /** Validated SBI bytes per disc index for an image launched in place. */
    private fun directSbi(context: Context, uri: Uri, name: String): Map<Int, ByteArray> {
        val resolver = context.contentResolver
        // A single-document grant may not allow listing its parent; the game still runs.
        val siblings = runCatching { siblingDocuments(resolver, uri) }.getOrNull() ?: return emptyMap()
        val result = LinkedHashMap<Int, ByteArray>()
        for ((disc, source) in Ps1Sbi.directSidecars(name, siblings.keys)) {
            readSbi(resolver, siblings.getValue(source))?.let {
                result[disc] = it
                println("@@ARMSX_SBI_STAGED@@ files=1 direct=$source disc=$disc")
            }
        }
        return result
    }

    private fun readSbi(resolver: ContentResolver, document: Uri): ByteArray? {
        val bytes = resolver.openInputStream(document)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > 1024 * 1024) throw IOException("SBI file is unexpectedly large")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: return null
        Ps1Sbi.validate(bytes)
        return bytes
    }

    private fun materializeSbi(
        resolver: ContentResolver,
        imageUri: Uri,
        imageName: String,
        localImage: File,
        cancelled: () -> Boolean,
        knownSiblings: Map<String, Uri>? = null,
    ) {
        // A single-document grant may not allow listing its parent. Don't break ordinary
        // games in that case; the core still checks protected games for a usable SBI.
        val siblings = knownSiblings ?: runCatching { siblingDocuments(resolver, imageUri) }
            .getOrElse { return }
        val count = Ps1Sbi.stage(imageName, localImage, siblings.keys, { name ->
            resolver.openInputStream(siblings.getValue(name))
                ?: throw IOException("Unable to read SBI file: $name")
        }, cancelled)
        if (count > 0) println("@@ARMSX_SBI_STAGED@@ files=$count")
    }

    private fun materializePlaylist(
        resolver: ContentResolver,
        playlistUri: Uri,
        root: File,
        depth: Int,
        includeSbi: Boolean,
        cancelled: () -> Boolean,
    ): File {
        val entries = Ps1SafText.playlistEntries(readSmallText(resolver, playlistUri))
        if (entries.isEmpty()) throw IOException("The selected playlist contains no discs")
        val siblings = siblingDocuments(resolver, playlistUri)
        for (entry in entries) {
            val requested = Ps1SafText.baseName(entry)
            val sibling = resolveReference(resolver, playlistUri, entry, siblings)
                ?: continue
            return materialize(resolver, sibling, requested, root, depth + 1, includeSbi, cancelled)
        }
        throw IOException("None of this playlist's discs could be opened (the first is ${entries.first()}). " +
            "If they are in another folder, add that folder as a game folder in ARMSX1, then launch it again.")
    }

    private fun playlistDiscs(resolver: ContentResolver, playlistUri: Uri): List<Ps1Playlist.Disc> =
        Ps1SafText.playlistEntries(readSmallText(resolver, playlistUri)).mapIndexed { index, reference ->
            val name = Ps1SafText.baseName(reference)
            val source = resolveReference(resolver, playlistUri, reference)
            Ps1Playlist.Disc(index, Ps1Playlist.discLabel(name, index), File(name), source != null,
                source?.toString().orEmpty())
        }

    private fun discsForImage(resolver: ContentResolver, image: Uri, name: String): List<Ps1Playlist.Disc> {
        val siblings = siblingDocuments(resolver, image)
        fun sameDocument(a: String, b: Uri): Boolean = runCatching {
            DocumentsContract.getDocumentId(Uri.parse(a)) == DocumentsContract.getDocumentId(b)
        }.getOrDefault(a == b.toString())
        val parent = parentDocumentUri(resolver, image)
        val parentSiblings = parent?.let { runCatching { siblingDocuments(resolver, it) }.getOrNull() }.orEmpty()
        for (candidates in listOf(siblings, parentSiblings)) {
            val playlists = candidates.filterKeys { Ps1SafText.extension(it) == "m3u" }.values
                .mapNotNull { runCatching { playlistDiscs(resolver, it) }.getOrNull() }
                .filter { discs -> discs.any { it.exists && sameDocument(it.path, image) } }
            if (playlists.size == 1) return playlists.single()
            if (playlists.size > 1) return emptyList()
        }
        return Ps1Playlist.siblingDiscNames(name, siblings.keys).mapIndexed { index, sibling ->
            Ps1Playlist.Disc(index, Ps1Playlist.discLabel(sibling, index), File(sibling), true,
                siblings.getValue(sibling).toString())
        }.takeIf { it.size > 1 }.orEmpty()
    }

    private fun copyDocument(
        resolver: ContentResolver,
        uri: Uri,
        localName: String,
        root: File,
        cancelled: () -> Boolean,
    ): File {
        val destination = File(root, localName)
        val partial = File(root, "$localName.part")
        try {
            if (cancelled() || Thread.currentThread().isInterrupted) throw IOException("Game preparation cancelled")
            val required = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (cursor.moveToFirst() && index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else -1L
                } ?: -1L
            }.getOrDefault(-1L)
            if (required > 0 && required > root.usableSpace - 16L * 1024 * 1024) {
                throw IOException("Not enough free app storage to stage this game from its document provider")
            }
            val input = resolver.openInputStream(uri)
                ?: throw IOException("The document provider did not return a readable stream")
            input.use { source ->
                partial.outputStream().use { target ->
                    val buffer = ByteArray(256 * 1024)
                    var sinceSpaceCheck = 16L * 1024 * 1024
                    while (true) {
                        if (sinceSpaceCheck >= 16L * 1024 * 1024) {
                            if (root.usableSpace < 16L * 1024 * 1024) {
                                throw IOException("Not enough free app storage to prepare this game")
                            }
                            sinceSpaceCheck = 0
                        }
                        if (cancelled() || Thread.currentThread().isInterrupted) throw IOException("Game preparation cancelled")
                        val count = source.read(buffer)
                        if (count < 0) break
                        target.write(buffer, 0, count)
                        sinceSpaceCheck += count
                    }
                }
            }
            if (partial.length() == 0L || (required >= 0 && partial.length() != required)) {
                throw IOException("The document provider returned an incomplete game file")
            }
            if (cancelled() || Thread.currentThread().isInterrupted) throw IOException("Game preparation cancelled")
            if (!partial.renameTo(destination)) {
                throw IOException("Unable to finish preparing the disc image")
            }
            println("@@ARMSX_SAF_STAGED@@ name=$localName bytes=${destination.length()}")
            return destination
        } catch (failure: Throwable) {
            partial.delete()
            throw IOException("Unable to prepare the selected game: ${failure.message}", failure)
        }
    }

    private fun readSmallText(resolver: ContentResolver, uri: Uri): String {
        val input = resolver.openInputStream(uri) ?: throw IOException("Unable to read document")
        return input.use {
            val bytes = ByteArray(MAX_TEXT_BYTES + 1)
            var count = 0
            while (count < bytes.size) {
                val read = it.read(bytes, count, bytes.size - count)
                if (read <= 0) break
                count += read
            }
            if (count > MAX_TEXT_BYTES) throw IOException("Playlist/CUE is unexpectedly large")
            bytes.decodeToString(0, count)
        }
    }

    /**
     * The address this app can open for a document another app handed over.
     *
     * A frontend (ES-DE, Daijisho, Beacon) that launches a game by its Storage Access Framework
     * address sends a document URI built on the frontend's own folder grant, for example
     * `.../tree/primary%3AROMs/document/primary%3AROMs%2Fpsx%2Fgame.chd`. Access is checked
     * against the tree named in the URI, and this app holds no grant for the frontend's tree, so
     * that URI is refused even when the very same file sits inside a folder the user has added
     * here (`.../tree/primary%3AROMs%2Fpsx`). The document id is the same either way, so when the
     * address as given cannot be opened, rebuild it on whichever of our own folder grants
     * contains that document.
     *
     * Returns [uriString] unchanged when it already opens (a FileProvider URI with its temporary
     * grant, or one of our own), when it is not a document URI, or when no grant covers it.
     * Blocking: opens the document. Call off the main thread.
     */
    fun ownAddress(context: Context, uriString: String): String {
        if (!uriString.startsWith("content://")) return uriString
        val resolver = context.contentResolver
        val uri = Uri.parse(uriString)
        if (canOpen(resolver, uri)) return uriString
        val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return uriString
        val grants = runCatching {
            resolver.persistedUriPermissions.filter { permission ->
                permission.isReadPermission && permission.uri.authority == uri.authority &&
                    DocumentsContract.isTreeUri(permission.uri)
            }.sortedByDescending { DocumentsContract.getTreeDocumentId(it.uri).length }
        }.getOrDefault(emptyList())
        for (permission in grants) {
            val root = DocumentsContract.getTreeDocumentId(permission.uri)
            val inside = id == root || id.startsWith("$root/") || (root.endsWith(':') && id.startsWith(root))
            if (!inside) continue
            val own = DocumentsContract.buildDocumentUriUsingTree(permission.uri, id)
            if (canOpen(resolver, own)) {
                println("@@ARMSX_SAF_REMAP@@ from=${uriString.take(160)} to=${own.toString().take(160)}")
                return own.toString()
            }
        }
        return uriString
    }

    /**
     * Whether [uriString] is addressed through one of this app's own persisted grants. A refusal
     * on such a URI means a folder the user gave us has stopped being honoured; a refusal on any
     * other URI only means somebody handed us a file we were never given access to.
     */
    fun underOwnGrant(context: Context, uriString: String): Boolean = runCatching {
        val uri = Uri.parse(uriString)
        context.contentResolver.persistedUriPermissions.any { permission ->
            permission.isReadPermission && permission.uri.authority == uri.authority && (
                permission.uri == uri || (
                    DocumentsContract.isTreeUri(permission.uri) && DocumentsContract.isTreeUri(uri) &&
                        DocumentsContract.getTreeDocumentId(permission.uri) == DocumentsContract.getTreeDocumentId(uri)
                    )
                )
        }
    }.getOrDefault(false)

    private fun canOpen(resolver: ContentResolver, uri: Uri): Boolean =
        runCatching { resolver.openFileDescriptor(uri, "r")?.use { true } ?: false }.getOrDefault(false)

    private fun displayName(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.takeIf(String::isNotBlank)?.let { return it }
            }
        }
        return DocumentFile.fromSingleUri(context, uri)?.name
            ?: uri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')
            ?: "game.bin"
    }

    // Retry null or partial provider results before treating a CUE sibling as missing.
    private fun siblingDocuments(resolver: ContentResolver, documentUri: Uri): Map<String, Uri> {
        val parent = parentDocumentUri(resolver, documentUri)
            ?: throw IOException("The document provider did not expose the CUE/playlist folder")
        return childDocuments(resolver, parent)
    }

    private fun childDocuments(resolver: ContentResolver, parent: Uri): Map<String, Uri> {
        val parentId = DocumentsContract.getDocumentId(parent)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(parent, parentId)
        val result = LinkedHashMap<String, Uri>()
        repeat(SIBLING_LIST_ATTEMPTS) { attempt ->
            val listing = LinkedHashMap<String, Uri>()
            var complete = false
            resolver.query(
                children,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getString(idIndex) ?: continue
                    val name = cursor.getString(nameIndex) ?: continue
                    listing[name] = DocumentsContract.buildDocumentUriUsingTree(parent, id)
                }
                complete = cursor.extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) != true
            }
            result.putAll(listing)
            if (complete && result.isNotEmpty()) return result
            if (attempt < SIBLING_LIST_ATTEMPTS - 1) android.os.SystemClock.sleep(SIBLING_LIST_RETRY_MS)
        }
        return result
    }

    private fun resolveReference(
        resolver: ContentResolver,
        documentUri: Uri,
        reference: String,
        siblings: Map<String, Uri> = emptyMap(),
    ): Uri? {
        if (reference.startsWith("content://")) return Uri.parse(reference)
        val segments = Ps1SafText.relativeSegments(reference)
        if (segments.last() == "..") return null
        var parent = parentDocumentUri(resolver, documentUri) ?: return null
        var children = if (siblings.isEmpty()) childDocuments(resolver, parent) else siblings
        // A folder above every granted tree, known only by its document id: "../psx-data/…" from
        // a playlist at the top of a picked folder. The walk goes on by id until it is back inside
        // a folder the user granted, such as psx-data itself or a folder holding both.
        var outside: String? = null
        segments.forEachIndexed { index, segment ->
            val last = index == segments.lastIndex
            val above = outside
            if (above != null) {
                outside = if (segment == "..") Ps1SafText.parentDocumentId(above) ?: return null
                    else Ps1SafText.childDocumentId(above, segment)
            } else if (segment == "..") {
                val up = parentDocumentUri(resolver, parent)
                if (up != null) {
                    parent = up
                    children = childDocuments(resolver, parent)
                    return@forEachIndexed
                }
                outside = Ps1SafText.parentDocumentId(DocumentsContract.getDocumentId(parent)) ?: return null
            } else {
                val child = children[segment]
                    ?: children.entries.firstOrNull { it.key.equals(segment, ignoreCase = true) }?.value
                    ?: childByName(resolver, parent, segment, isParent = true)
                    ?: return null
                if (last) return child
                parent = child
                children = childDocuments(resolver, parent)
                return@forEachIndexed
            }
            val inside = grantedDocument(resolver, parent.authority, outside!!)
            if (inside == null) {
                if (last) return null
                return@forEachIndexed
            }
            if (last) return inside
            parent = inside
            children = childDocuments(resolver, parent)
            outside = null
        }
        return null
    }

    /** [id] through the narrowest granted folder that holds it, if it exists there. */
    private fun grantedDocument(resolver: ContentResolver, authority: String?, id: String): Uri? {
        val grants = runCatching {
            resolver.persistedUriPermissions.filter { permission ->
                permission.isReadPermission && permission.uri.authority == authority &&
                    DocumentsContract.isTreeUri(permission.uri)
            }.sortedByDescending { DocumentsContract.getTreeDocumentId(it.uri).length }
        }.getOrDefault(emptyList())
        for (permission in grants) {
            val inside = Ps1SafText.insideTree(DocumentsContract.getTreeDocumentId(permission.uri), id) ?: continue
            val document = DocumentsContract.buildDocumentUriUsingTree(permission.uri, inside)
            val exists = runCatching {
                resolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                    ?.use { it.moveToFirst() } ?: false
            }.getOrDefault(false)
            if (exists) return document
        }
        return null
    }

    // Path-based providers can resolve a child omitted from the folder listing.
    private fun childByName(resolver: ContentResolver, documentUri: Uri, name: String, isParent: Boolean = false): Uri? =
        runCatching {
            val parent = if (isParent) documentUri else parentDocumentUri(resolver, documentUri) ?: return null
            val parentId = DocumentsContract.getDocumentId(parent)
            val childId = parentId + (if (parentId.endsWith(':')) "" else "/") + name
            val child = DocumentsContract.buildDocumentUriUsingTree(parent, childId)
            resolver.query(child, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) child else null }
        }.getOrNull()

    private fun parentDocumentUri(resolver: ContentResolver, uri: Uri): Uri? {
        // A document picked separately can still use an existing ROM-folder tree grant.
        val treeDocument = runCatching {
            if (DocumentsContract.isTreeUri(uri)) uri else {
                val id = DocumentsContract.getDocumentId(uri)
                val grant = resolver.persistedUriPermissions.filter { permission ->
                    permission.isReadPermission && permission.uri.authority == uri.authority &&
                        DocumentsContract.isTreeUri(permission.uri)
                }.sortedByDescending { DocumentsContract.getTreeDocumentId(it.uri).length }
                    .firstOrNull { permission ->
                        val root = DocumentsContract.getTreeDocumentId(permission.uri)
                        id == root || id.startsWith("$root/") || (root.endsWith(':') && id.startsWith(root))
                    }
                grant?.let { DocumentsContract.buildDocumentUriUsingTree(it.uri, id) } ?: uri
            }
        }.getOrDefault(uri)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val path = DocumentsContract.findDocumentPath(resolver, treeDocument)?.path.orEmpty()
                if (path.size >= 2) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeDocument, path[path.lastIndex - 1])
                }
            }
        }
        return runCatching {
            val id = DocumentsContract.getDocumentId(treeDocument)
            val treeRoot = DocumentsContract.getTreeDocumentId(treeDocument)
            if (id == treeRoot) return null
            val parentId = if ('/' in id) id.substringBeforeLast('/')
                else if (':' in id) id.substringBefore(':') + ":" else ""
            parentId.takeIf(String::isNotBlank)?.let {
                DocumentsContract.buildDocumentUriUsingTree(treeDocument, it)
            }
        }.getOrNull()
    }
}
