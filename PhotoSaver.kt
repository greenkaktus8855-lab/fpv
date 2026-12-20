package com.fpvvision.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Сохраняет снимок с эффектами в галерею: Pictures/FPV Vision. */
object PhotoSaver {

    private const val TAG = "PhotoSaver"
    private const val FOLDER = "FPV Vision"
    private const val QUALITY = 95

    fun save(context: Context, frame: RawFrame): Boolean {
        return try {
            val bitmap = toBitmap(frame)
            val name = "FPV_" +
                SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
            val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveMediaStore(context, bitmap, name)
            } else {
                saveLegacy(context, bitmap, name)
            }
            bitmap.recycle()
            ok
        } catch (e: Exception) {
            Log.e(TAG, "Save failed", e)
            false
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "Out of memory while saving", e)
            false
        }
    }

    /** RGBA-байты OpenGL (строки снизу вверх) -> Bitmap с правильной ориентацией. */
    private fun toBitmap(frame: RawFrame): Bitmap {
        val w = frame.width
        val h = frame.height
        val ints = frame.pixels.order(ByteOrder.nativeOrder()).asIntBuffer()
        val out = IntArray(w * h)
        val row = IntArray(w)
        for (y in 0 until h) {
            ints.position(y * w)
            ints.get(row, 0, w)
            val dst = (h - 1 - y) * w
            for (x in 0 until w) {
                val p = row[x]
                out[dst + x] = (0xFF shl 24) or
                    ((p and 0xFF) shl 16) or
                    (p and 0xFF00) or
                    ((p shr 16) and 0xFF)
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun saveMediaStore(context: Context, bitmap: Bitmap, name: String): Boolean {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$FOLDER")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false
        return try {
            val stream = resolver.openOutputStream(uri) ?: throw IOException("No output stream")
            stream.use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        } catch (e: Exception) {
            Log.e(TAG, "MediaStore save failed", e)
            resolver.delete(uri, null, null)
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(context: Context, bitmap: Bitmap, name: String): Boolean {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            FOLDER
        )
        if (!dir.exists() && !dir.mkdirs()) return false
        val file = File(dir, name)
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
        MediaScannerConnection.scanFile(
            context, arrayOf(file.absolutePath), arrayOf("image/jpeg"), null
        )
        return true
    }
}
