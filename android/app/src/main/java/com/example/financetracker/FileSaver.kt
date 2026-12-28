package com.example.financetracker

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Saves files the page makes (backup, CSV, images). A WebView drops blob downloads, so the page hands
 * the file over in base64 pieces: [start], [append], [finish]. The pieces go to a private cache file
 * first. Android 10 and later then copies it to Downloads, which needs no permission; Android 9 and
 * older shows Android's own Save screen. With a folder from [pickFolder], the file goes there instead.
 * [onResult] gets the id, a status (saved, cancelled, full, gone or failed) and the saved name; gone
 * means the folder can't be used any more. [onFolder] gets the picked folder's address and name, or "". The cache copy stays about an hour so [share] can offer it.
 */
class FileSaver(
    private val activity: ComponentActivity,
    private val onFolder: (String, String) -> Unit,
    private val onResult: (String, String, String) -> Unit
) {
    private class FolderGone : IOException("folder gone")
    private class Item(val name: String, val mime: String, val file: File) { @Volatile var error: String? = null }

    private val items = ConcurrentHashMap<String, Item>()
    private val worker = Executors.newSingleThreadExecutor()
    private var asking: String? = null
    private val root get() = File(activity.cacheDir, "saves")

    private val saveScreen = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val id = asking ?: return@registerForActivityResult
        asking = null
        val item = items[id] ?: return@registerForActivityResult report(id, "failed")
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@registerForActivityResult report(id, "cancelled")
        run(id) { copyTo(item, uri); item.name }
    }

    private val folderScreen = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val tree = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || tree == null) return@registerForActivityResult onFolder("", "")
        try {
            val resolver = activity.contentResolver
            // Keeps the access after a restart. Android limits how many are kept, so the oldest go first.
            resolver.takePersistableUriPermission(tree, FOLDER_ACCESS)
            resolver.persistedUriPermissions.sortedByDescending { it.persistedTime }.drop(KEEP_FOLDERS)
                .forEach { try { resolver.releasePersistableUriPermission(it.uri, FOLDER_ACCESS) } catch (_: Exception) { } }
            onFolder(tree.toString(), folderName(tree))
        } catch (_: Exception) { onFolder("", "") }
    }

    /** Opens Android's folder picker; the answer goes to [onFolder]. */
    fun pickFolder() {
        val ask = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(FOLDER_ACCESS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        activity.runOnUiThread { try { folderScreen.launch(ask) } catch (_: Exception) { onFolder("", "") } }
    }

    private fun folderDocument(tree: Uri) = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun nameOf(document: Uri): String? =
        activity.contentResolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }

    private fun folderName(tree: Uri): String = try { nameOf(folderDocument(tree)) } catch (_: Exception) { null } ?: "Folder"

    /** Saves into [folder], which must be one the person picked. Android adds " (1)" to a name already taken. */
    fun finish(id: String, folder: String) {
        val item = items[id] ?: return report(id, "failed")
        item.error?.let { return report(id, it) }
        run(id) {
            val tree = Uri.parse(folder)
            val resolver = activity.contentResolver
            if (resolver.persistedUriPermissions.none { it.uri == tree && it.isWritePermission }) throw FolderGone()
            val made = try {
                val parent = folderDocument(tree)
                if (nameOf(parent) == null) throw FolderGone()
                DocumentsContract.createDocument(resolver, parent, item.mime, item.name) ?: throw IOException("no entry")
            } catch (e: Exception) {
                throw if (e is FileNotFoundException || e is SecurityException || e is IllegalArgumentException) FolderGone() else e
            }
            try { copyTo(item, made) } catch (e: Exception) {
                // Never leave half a file behind.
                try { DocumentsContract.deleteDocument(resolver, made) } catch (_: Exception) { }
                throw e
            }
            try { nameOf(made) } catch (_: Exception) { null } ?: item.name
        }
    }

    /** Removes cache copies older than an hour. Also runs when the app opens. */
    fun clearOld() {
        root.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - KEEP_MS }?.forEach {
            items.remove(it.name); it.deleteRecursively()
        }
    }

    /** Begins a file and returns its id, or "" for a type that isn't allowed. [finish] reports any error. */
    fun start(name: String, mime: String): String {
        if (mime !in TYPES) return ""
        val id = UUID.randomUUID().toString()
        val dir = File(root, id)
        val safe = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "-").trimStart('.', ' ', '-').take(100).ifEmpty { "file" }
        val item = Item(safe, mime, File(dir, safe))
        items[id] = item
        try {
            clearOld()
            if (!dir.mkdirs()) throw IOException("no folder")
        } catch (e: Exception) { item.error = statusOf(e) }
        return id
    }

    fun append(id: String, base64: String): Boolean {
        val item = items[id] ?: return false
        if (item.error != null) return false
        return try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (item.file.length() + bytes.size > MAX_BYTES) throw IOException("too large")
            FileOutputStream(item.file, true).use { it.write(bytes) }
            true
        } catch (e: Exception) { item.error = statusOf(e); false }
    }

    fun finish(id: String) {
        val item = items[id] ?: return report(id, "failed")
        item.error?.let { return report(id, it) }
        if (Build.VERSION.SDK_INT >= 29) run(id) { saveToDownloads(item) }
        else activity.runOnUiThread {
            if (asking != null) return@runOnUiThread report(id, "failed")
            asking = id
            try {
                saveScreen.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(item.mime).putExtra(Intent.EXTRA_TITLE, item.name))
            } catch (_: Exception) { asking = null; report(id, "failed") }
        }
    }

    /** Opens Android's share menu for files saved in this session; [json] is an array of their ids. */
    fun share(json: String): Boolean = try {
        val ids = JSONArray(json)
        val chosen = (0 until ids.length()).mapNotNull { items[ids.getString(it)] }.filter { it.file.exists() }
        if (chosen.isEmpty()) false else {
            val uris = ArrayList(chosen.map { FileProvider.getUriForFile(activity, "${activity.packageName}.files", it.file) })
            val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            send.type = chosen[0].mime
            // The clip carries the read permission to whichever app is picked.
            send.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.runOnUiThread { try { activity.startActivity(Intent.createChooser(send, null)) } catch (_: Exception) { } }
            true
        }
    } catch (_: Exception) { false }

    private fun run(id: String, save: () -> String) = worker.execute {
        try { val name = save(); report(id, "saved", name) } catch (e: Exception) { report(id, statusOf(e)) }
    }

    @RequiresApi(29)
    private fun saveToDownloads(item: Item): String {
        val resolver = activity.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("no entry")
        try {
            copyTo(item, uri)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            // Never leave half a file behind.
            try { resolver.delete(uri, null, null) } catch (_: Exception) { }
            throw e
        }
        // Android adds " (1)" when the name is already taken.
        return try {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) { null } ?: item.name
    }

    private fun copyTo(item: Item, uri: Uri) {
        val out = activity.contentResolver.openOutputStream(uri) ?: throw IOException("no stream")
        out.use { o -> item.file.inputStream().use { it.copyTo(o) } }
    }

    private fun report(id: String, status: String, name: String = "") {
        if (status != "saved") items.remove(id)?.file?.parentFile?.deleteRecursively()
        activity.runOnUiThread { onResult(id, status, name) }
    }

    // Android doesn't always pass the "no space" error on, so also look at what is left.
    private fun statusOf(e: Throwable): String {
        if (e is FolderGone) return "gone"
        val noSpace = generateSequence(e) { it.cause }.take(5).any { it is ErrnoException && it.errno == OsConstants.ENOSPC }
        return if (noSpace || activity.cacheDir.usableSpace < LOW_SPACE) "full" else "failed"
    }

    companion object {
        private val TYPES = setOf("application/json", "text/csv", "image/png", "image/jpeg")
        private const val FOLDER_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private const val KEEP_FOLDERS = 20
        private const val MAX_BYTES = 200L * 1024 * 1024
        private const val LOW_SPACE = 20L * 1024 * 1024
        private const val KEEP_MS = 60 * 60 * 1000L
    }
}
