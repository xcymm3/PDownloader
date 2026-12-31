package com.pdownloader.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import com.pdownloader.browser.media.stableId
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.Executors

/** Keep open-tab snapshots with the session. Serialize writes and reads across Activity recreation. */
internal class TabPreviewStore(context: Context) {
    private val directory = File(context.noBackupFilesDir, "tab-previews")
    private val legacy = File(context.cacheDir, "tab-previews")

    private companion object {
        val io = Executors.newSingleThreadExecutor()
    }

    private fun file(id: String, root: File = directory) = AtomicFile(File(root, "${stableId(id)}.jpg"))

    fun save(id: String, url: String, bitmap: Bitmap) {
        io.execute {
            val target = file(id)
            runCatching {
                val stream = target.startWrite()
                try {
                    DataOutputStream(stream).writeUTF(url)
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 78, stream))
                    target.finishWrite(stream)
                    file(id, legacy).delete()
                } catch (error: Exception) {
                    target.failWrite(stream)
                    throw error
                }
            }
        }
    }

    fun load(id: String, url: String, onLoaded: (Bitmap) -> Unit) {
        io.execute {
            val target = file(id).takeIf { it.baseFile.exists() } ?: file(id, legacy)
            val bitmap = runCatching {
                DataInputStream(target.openRead()).use {
                    if (it.readUTF() == url) BitmapFactory.decodeStream(it) else null
                }
            }.getOrNull()
            if (bitmap != null) onLoaded(bitmap)
        }
    }

    fun remove(id: String) {
        io.execute {
            file(id).delete()
            file(id, legacy).delete()
        }
    }
}
