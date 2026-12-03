package com.tapattend.nfc.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Stores manually uploaded school logos persistently in app-private storage
 * (`filesDir/school_logos/`) keyed by school/university so once uploaded for a
 * school, it remains available across all sessions while the app is installed.
 */
object SchoolLogoStore {
    private const val DIR_NAME = "school_logos"
    private const val MAX_DIM = 512

    var logoRevision by mutableIntStateOf(0)
        private set

    private val bitmapCache = ConcurrentHashMap<String, Bitmap>()

    fun resolveSchoolKey(universityId: String, universityName: String = ""): String {
        val cleanId = universityId.trim().lowercase()
        return if (cleanId.isNotBlank() && cleanId != "custom") {
            cleanId.replace(Regex("[^a-z0-9_-]"), "_")
        } else {
            val cleanName = universityName.trim().lowercase()
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .ifBlank { "custom" }
            "custom_$cleanName"
        }
    }

    private fun logoFile(context: Context, universityId: String, universityName: String = ""): File {
        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        val key = resolveSchoolKey(universityId, universityName)
        return File(dir, "logo_$key.png")
    }

    fun hasCustomLogo(context: Context, universityId: String, universityName: String = ""): Boolean {
        val key = resolveSchoolKey(universityId, universityName)
        if (bitmapCache.containsKey(key)) return true
        return logoFile(context, universityId, universityName).exists()
    }

    fun getLogoBitmap(context: Context, universityId: String, universityName: String = ""): Bitmap? {
        val key = resolveSchoolKey(universityId, universityName)
        bitmapCache[key]?.let { return it }

        val file = logoFile(context, universityId, universityName)
        if (!file.exists()) return null

        return try {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            if (bmp != null) {
                bitmapCache[key] = bmp
            }
            bmp
        } catch (_: Exception) {
            null
        }
    }

    fun getLogoDataUri(context: Context, universityId: String, universityName: String = ""): String? {
        val file = logoFile(context, universityId, universityName)
        if (!file.exists()) return null
        return try {
            val bytes = file.readBytes()
            if (bytes.isEmpty()) return null
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            "data:image/png;base64,$b64"
        } catch (_: Exception) {
            null
        }
    }

    fun saveLogoFromUri(
        context: Context,
        uri: Uri,
        universityId: String,
        universityName: String = ""
    ): Boolean {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return false

            var sampleSize = 1
            while (boundsOpts.outWidth / sampleSize > MAX_DIM * 2 ||
                boundsOpts.outHeight / sampleSize > MAX_DIM * 2
            ) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return false

            val maxSide = maxOf(decoded.width, decoded.height)
            val finalBmp = if (maxSide > MAX_DIM) {
                val scale = MAX_DIM.toFloat() / maxSide.toFloat()
                val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val outFile = logoFile(context, universityId, universityName)
            FileOutputStream(outFile).use { fos ->
                finalBmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }

            val key = resolveSchoolKey(universityId, universityName)
            bitmapCache[key] = finalBmp
            logoRevision++
            true
        } catch (_: Exception) {
            false
        }
    }

    fun removeLogo(context: Context, universityId: String, universityName: String = "") {
        val key = resolveSchoolKey(universityId, universityName)
        bitmapCache.remove(key)
        val file = logoFile(context, universityId, universityName)
        if (file.exists()) {
            file.delete()
        }
        logoRevision++
    }

    fun bitmapToDataUri(bitmap: Bitmap): String {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        return "data:image/png;base64,$b64"
    }
}
