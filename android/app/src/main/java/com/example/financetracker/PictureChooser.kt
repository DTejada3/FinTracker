package com.example.financetracker

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import java.io.File

/**
 * Answers the page's <input type="file"> fields. A WebView opens no picker unless the app gives it one.
 * Shows Android's chooser with the camera and the photo / file pickers. Neither needs a storage
 * permission: the pickers hand over only the picture chosen, and the camera writes into this app's
 * cache through a FileProvider. The CAMERA permission is left out on purpose: declaring it would
 * make Android require it before the camera app can be asked for a photo.
 */
class PictureChooser(private val activity: ComponentActivity) {
    private var callback: ValueCallback<Array<Uri>>? = null
    private var cameraFile: File? = null
    private var cameraUri: Uri? = null
    private var multiple = false

    private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val picked = if (result.resultCode != Activity.RESULT_OK) null else {
            val clip = data?.clipData
            when {
                clip != null && clip.itemCount > 0 -> Array(clip.itemCount) { clip.getItemAt(it).uri }
                data?.data != null -> arrayOf(data.data!!)
                else -> cameraUri?.takeIf { cameraFile?.length() ?: 0L > 0L }?.let { arrayOf(it) }
            }
        }
        // Android's photo picker may let people tick several even for a one-picture field: keep the first.
        finish(if (multiple) picked else picked?.take(1)?.toTypedArray())
    }

    /** Called from WebChromeClient.onShowFileChooser. Always answers the callback, or the page can't ask again. */
    fun show(filePathCallback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        finish(null)
        callback = filePathCallback
        multiple = params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        val accept = params.acceptTypes.filter { it.isNotBlank() }
        val images = accept.isEmpty() || accept.all { it.startsWith("image/") }
        val pick = Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(if (images) "image/*" else "*/*")
        // Only add the option when a field takes several files: some pickers go multi-select when it is present at all.
        if (multiple) pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        val extras = mutableListOf<Intent>()
        if (images) cameraIntent()?.let(extras::add)
        val chooser = Intent.createChooser(pick, "Add a picture")
            .putExtra(Intent.EXTRA_INITIAL_INTENTS, extras.toTypedArray())
        return try {
            launcher.launch(chooser); true
        } catch (_: Exception) {
            finish(null); false
        }
    }

    private fun cameraIntent(): Intent? = try {
        val dir = File(activity.cacheDir, "camera").apply { mkdirs() }
        // Keep only the newest photo; older ones were already read into the page.
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "photo_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        cameraFile = file; cameraUri = uri
        Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (_: Exception) { cameraFile = null; cameraUri = null; null }

    private fun finish(result: Array<Uri>?) {
        callback?.onReceiveValue(result)
        callback = null
    }
}
