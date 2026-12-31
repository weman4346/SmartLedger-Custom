package com.smartledger.ui.theme

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val PHOTO_LIMIT = 2400

/** Bound the allocation at decode time, including for very wide panoramas. */
internal fun computeInSampleSize(srcWidth: Int, srcHeight: Int, maxDim: Int = PHOTO_LIMIT): Int {
    if (srcWidth <= 0 || srcHeight <= 0 || maxDim <= 0) return 1
    val longest = maxOf(srcWidth, srcHeight)
    var sample = 1
    while (longest > maxDim.toLong() * sample && sample <= Int.MAX_VALUE / 2) sample *= 2
    return sample
}

/** Rotate clockwise first, then mirror the result left to right. */
internal fun exifRotationDegrees(orientation: Int): Pair<Float, Boolean> = when (orientation) {
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> 0f to true
    ExifInterface.ORIENTATION_ROTATE_180 -> 180f to false
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180f to true
    ExifInterface.ORIENTATION_TRANSPOSE -> 90f to true
    ExifInterface.ORIENTATION_ROTATE_90 -> 90f to false
    ExifInterface.ORIENTATION_TRANSVERSE -> 270f to true
    ExifInterface.ORIENTATION_ROTATE_270 -> 270f to false
    else -> 0f to false
}

/** Both files live on the same private volume. Never unlink the previous image first. */
internal fun atomicReplaceFile(tempFile: File, targetFile: File, writeTemp: () -> Unit = {}) {
    require(tempFile != targetFile)
    try {
        targetFile.parentFile?.let { Files.createDirectories(it.toPath()) }
        writeTemp()
        if (!tempFile.isFile || tempFile.length() == 0L) throw IOException("Missing or empty photo")
        Files.move(tempFile.toPath(), targetFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        if (tempFile.isFile) tempFile.delete()
    }
}

internal object CustomPhotoStore {
    private val writer = Mutex()
    private fun target(context: Context) = File(context.filesDir, "skins/custom_home_bg.webp")

    fun exists(context: Context): Boolean = target(context).let { it.isFile && it.length() > 0L }

    suspend fun importFromUri(context: Context, uri: Uri): Result<File> = withContext(Dispatchers.IO) {
        writer.withLock {
            photoResult {
                val file = target(context)
                val temp = File(file.parentFile, "${file.name}.tmp")
                atomicReplaceFile(temp, file) {
                    val resolver = context.contentResolver
                    val orientation = readOrientation(resolver, uri)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    val options = decodeOptions(bounds, PHOTO_LIMIT)
                    ensureActive()
                    val source = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                        ?: throw IOException("Cannot decode selected photo")
                    encode(source, orientation, temp)
                    ensureActive()
                }
                file
            }
        }
    }

    private fun readOrientation(resolver: ContentResolver, uri: Uri): Int = try {
        resolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: Exception) {
        // The stream may still decode even when its metadata is missing or malformed.
        ExifInterface.ORIENTATION_NORMAL
    }

    private fun encode(source: Bitmap, orientation: Int, temp: File) {
        var photo = source
        try {
            photo = orient(source, orientation)
            if (photo !== source) source.recycle()
            temp.outputStream().use { output ->
                if (!photo.compress(webpFormat(), 88, output)) throw IOException("WebP encode failed")
                output.fd.sync()
            }
        } finally {
            photo.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun webpFormat() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Bitmap.CompressFormat.WEBP_LOSSY
    } else Bitmap.CompressFormat.WEBP

    private fun orient(source: Bitmap, orientation: Int): Bitmap {
        val (rotation, mirror) = exifRotationDegrees(orientation)
        val scale = minOf(1f, PHOTO_LIMIT.toFloat() / maxOf(source.width, source.height))
        if (rotation == 0f && !mirror && scale == 1f) return source
        val matrix = Matrix().apply {
            setRotate(rotation)
            postScale(if (mirror) -scale else scale, scale)
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun decodeOptions(bounds: BitmapFactory.Options, maxDim: Int): BitmapFactory.Options {
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || maxDim <= 0) throw IOException("Invalid photo size")
        return BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
            inScaled = false
        }
    }

    suspend fun loadBitmap(context: Context): Bitmap? = load(context, PHOTO_LIMIT)

    suspend fun loadThumbnail(context: Context, maxDim: Int = 160): Bitmap? = load(context, maxDim)

    private suspend fun load(context: Context, maxDim: Int): Bitmap? = withContext(Dispatchers.IO) {
        photoResult {
            // One descriptor keeps the bounds and pixels consistent even across an atomic swap.
            target(context).inputStream().use { input ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(input, null, bounds)
                input.channel.position(0)
                BitmapFactory.decodeStream(input, null, decodeOptions(bounds, maxDim))
            }
        }.getOrNull()
    }

    private inline fun <T> photoResult(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    } catch (failure: OutOfMemoryError) {
        Result.failure(failure)
    }
}
