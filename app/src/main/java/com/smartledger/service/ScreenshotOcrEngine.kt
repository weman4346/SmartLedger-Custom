package com.smartledger.service

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine

internal fun screenshotSampleSize(width: Int, height: Int): Int {
    val longest = maxOf(width, height)
    var sample = 1
    while (longest > 1600L * sample) sample *= 2
    return sample
}

internal data class OcrLine(val text: String, val left: Int, val cy: Float, val height: Int)

// 小号货币符号和大号金额常共用基线，中心点可能相差近半个大字。
private fun OcrLine.sharesBand(anchor: OcrLine): Boolean {
    val tolerance = maxOf(0.55f * minOf(height, anchor.height), 0.45f * maxOf(height, anchor.height))
    return abs(cy - anchor.cy) <= tolerance
}

internal fun groupScreenshotLines(lines: List<OcrLine>): List<String> {
    val bands = mutableListOf<MutableList<OcrLine>>()
    for (line in lines.sortedBy { it.cy }) {
        val band = bands.lastOrNull()
        if (band != null && line.sharesBand(band.first())) {
            band.add(line)
        } else {
            bands.add(mutableListOf(line))
        }
    }
    return bands.map { row -> row.sortedBy { it.left }.joinToString(" ") { it.text } }
}

/** 限单个 IO 协程使用。只有成功解码候选截图后才加载中文模型。 */
internal class ScreenshotOcrEngine(private val resolver: ContentResolver) : AutoCloseable {
    private var client: TextRecognizer? = null

    private fun decode(uri: Uri): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inSampleSize = screenshotSampleSize(options.outWidth, options.outHeight)
        options.inJustDecodeBounds = false
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    suspend fun recognize(uri: Uri): List<String> {
        try {
            val bitmap = decode(uri) ?: return emptyList()
            var task: Task<Text>? = null
            try {
                currentCoroutineContext().ensureActive()
                val recognizer = client ?: TextRecognition.getClient(
                    ChineseTextRecognizerOptions.Builder().build()
                ).also { client = it }
                task = recognizer.process(InputImage.fromBitmap(bitmap, 0))
                val result = task.awaitText() ?: return emptyList()
                val lines = result.textBlocks.flatMap { block ->
                    block.lines.mapNotNull { line ->
                        val box = line.boundingBox ?: return@mapNotNull null
                        if (box.isEmpty || line.text.isBlank()) return@mapNotNull null
                        OcrLine(line.text, box.left, box.exactCenterY(), box.height())
                    }
                }
                return groupScreenshotLines(lines)
            } finally {
                // 取消协程不会取消原生识别，必须等任务释放输入再回收位图。
                if (task != null && !task.isComplete) {
                    task.addOnCompleteListener { bitmap.recycle() }
                } else {
                    bitmap.recycle()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("ScreenshotOCR", "无法读取或识别截图", e)
            return emptyList()
        } catch (e: OutOfMemoryError) {
            Log.w("ScreenshotOCR", "截图识别内存不足", e)
            return emptyList()
        }
    }

    private suspend fun Task<Text>.awaitText(): Text? = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener { done ->
            if (!continuation.isActive) return@addOnCompleteListener
            if (!done.isSuccessful && !done.isCanceled) {
                Log.w("ScreenshotOCR", "本地中文识别失败", done.exception)
            }
            continuation.resume(if (done.isSuccessful) done.result else null)
        }
    }

    override fun close() {
        client?.close()
        client = null
    }
}
