package com.example.omnicam

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface

/** 拍照后可叠加的滤镜。 */
enum class Filter(val label: String) {
    NONE("原图"),
    BLACK_WHITE("黑白"),
    VINTAGE("复古"),
    COOL("冷色"),
    WARM("暖色"),
    HIGH_CONTRAST("高对比")
}

object ImageProcessor {

    private const val MAX_DIMENSION = 4096

    /** 解码图片并按 EXIF 方向旋正，同时限制最大边长，避免大图占满内存。 */
    fun decodeWithRotation(path: String): Bitmap? {
        var bitmap = BitmapFactory.decodeFile(path) ?: return null

        val matrix = Matrix()
        val orientation = try {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (t: Throwable) {
            ExifInterface.ORIENTATION_NORMAL
        }
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
        }
        if (!matrix.isIdentity) {
            val rotated = Bitmap.createBitmap(
                bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true
            )
            if (rotated !== bitmap) bitmap.recycle()
            bitmap = rotated
        }

        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide > MAX_DIMENSION) {
            val scale = MAX_DIMENSION.toFloat() / maxSide
            val scaled = Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true
            )
            if (scaled !== bitmap) bitmap.recycle()
            bitmap = scaled
        }
        return bitmap
    }

    /** 用 ColorMatrix 实现滤镜，返回新的位图；原图为 NONE 时直接返回原图。 */
    fun applyFilter(source: Bitmap, filter: Filter): Bitmap {
        if (filter == Filter.NONE) return source

        val matrix = ColorMatrix()
        when (filter) {
            Filter.NONE -> {}
            Filter.BLACK_WHITE -> matrix.setSaturation(0f)
            Filter.VINTAGE -> matrix.set(
                floatArrayOf(
                    0.393f, 0.769f, 0.189f, 0f, 0f,
                    0.349f, 0.686f, 0.168f, 0f, 0f,
                    0.272f, 0.534f, 0.131f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            Filter.COOL -> matrix.setScale(0.85f, 1.0f, 1.15f, 1f)
            Filter.WARM -> matrix.setScale(1.15f, 1.0f, 0.85f, 1f)
            Filter.HIGH_CONTRAST -> {
                val c = 1.3f
                val t = (1f - c) * 128f
                matrix.set(
                    floatArrayOf(
                        c, 0f, 0f, 0f, t,
                        0f, c, 0f, 0f, t,
                        0f, 0f, c, 0f, t,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            }
        }

        val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(source, 0f, 0f, paint)
        return result
    }

    /** 在图片左下角绘制水印文字（可多行，例如时间 + 自定义文字）。 */
    fun drawWatermark(source: Bitmap, lines: List<String>): Bitmap {
        if (lines.isEmpty()) return source
        val result = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
        val canvas = Canvas(result)

        val textSize = maxOf(result.width / 30f, 24f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            isFakeBoldText = true
            setShadowLayer(textSize / 8f, 0f, textSize / 16f, Color.BLACK)
        }

        val pad = result.width / 30f
        val lineHeight = textSize * 1.3f
        var baseline = result.height - pad - (lines.size - 1) * lineHeight
        for (line in lines) {
            canvas.drawText(line, pad, baseline, paint)
            baseline += lineHeight
        }
        return result
    }

    /** 保存位图到相册（Pictures/OmniCam），Android 10+ 无需存储权限。 */
    fun saveBitmapToGallery(context: Context, bitmap: Bitmap, displayName: String): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/OmniCam")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        } catch (t: Throwable) {
            null
        } ?: return null

        return try {
            val written = resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            } ?: false
            if (!written) {
                resolver.delete(uri, null, null)
                return null
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (t: Throwable) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Throwable) {
            }
            null
        }
    }

    /** 把外部 Uri（例如文档扫描的页面）复制到相册。 */
    fun copyUriToGallery(context: Context, source: Uri, displayName: String): Boolean {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/OmniCam")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val target = try {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        } catch (t: Throwable) {
            null
        } ?: return false

        return try {
            var copied = false
            resolver.openInputStream(source)?.use { input ->
                resolver.openOutputStream(target)?.use { output ->
                    input.copyTo(output)
                    copied = true
                }
            }
            if (!copied) {
                resolver.delete(target, null, null)
                return false
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(target, values, null, null)
            true
        } catch (t: Throwable) {
            try {
                resolver.delete(target, null, null)
            } catch (_: Throwable) {
            }
            false
        }
    }

    /** 把文档扫描生成的 PDF 复制到下载目录（Download/OmniCam）。 */
    fun copyUriToDownloads(context: Context, source: Uri, displayName: String): Boolean {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/OmniCam"
            )
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val target = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (t: Throwable) {
            null
        } ?: return false

        return try {
            var copied = false
            resolver.openInputStream(source)?.use { input ->
                resolver.openOutputStream(target)?.use { output ->
                    input.copyTo(output)
                    copied = true
                }
            }
            if (!copied) {
                resolver.delete(target, null, null)
                return false
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(target, values, null, null)
            true
        } catch (t: Throwable) {
            try {
                resolver.delete(target, null, null)
            } catch (_: Throwable) {
            }
            false
        }
    }
}
