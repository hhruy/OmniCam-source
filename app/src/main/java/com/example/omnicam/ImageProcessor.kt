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

/**
 * 拍照后可叠加的滤镜。lutAsset 不为空时使用 assets 中的 3D LUT 文件。
 * [label] 用于选择对话框等宽地方；[shortLabel] 用于滤镜网格 / 参数条这类窄格子，避免长名字被截断。
 */
enum class Filter(val label: String, val shortLabel: String, val lutAsset: String?) {
    NONE("原图", "原图", null),
    BLACK_WHITE("黑白", "黑白", null),
    VINTAGE("复古", "复古", null),
    COOL("冷色", "冷色", null),
    WARM("暖色", "暖色", null),
    HIGH_CONTRAST("高对比", "高对比", null),
    APPLE_LOG2("Apple Log 2", "Apple Log2", "luts/apple_log2.cube"),
    MI_FANHUA("小米·繁华如梦", "小米繁华", "luts/mi_fanhua.cube"),
    FILM("胶片", "胶片", null),
    TEAL_ORANGE("青橙", "青橙", null),
    NEGATIVE("负片", "负片", null)
}

object ImageProcessor {

    private const val MAX_DIMENSION = 4096

    /** 解码图片并按 EXIF 方向旋正，同时限制最大边长，避免大图占满内存。 */
    fun decodeWithRotation(path: String): Bitmap? {
        // 先读尺寸，必要时用 inSampleSize 采样解码，避免超高清照片直接占满内存
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var inSampleSize = 1
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            var maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxSide / inSampleSize > MAX_DIMENSION) inSampleSize *= 2
        }
        val decodeOptions = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
        val decoded = BitmapFactory.decodeFile(path, decodeOptions) ?: return null

        val orientation = try {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (t: Throwable) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val oriented = applyExifOrientation(decoded, orientation)
        return limitBitmapSize(oriented, MAX_DIMENSION)
    }

    /**
     * 从相册 Uri 解码图片，供“相册识码”使用。
     * 通过双流读取（一次读尺寸、一次采样解码）控制内存，同时按 EXIF 方向旋正。
     */
    fun decodeBitmapFromUri(context: Context, uri: Uri, maxDimension: Int = 2048): Bitmap? {
        val limit = maxDimension.coerceAtLeast(1)
        val resolver = context.contentResolver

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        } catch (t: Throwable) {
            return null
        }

        var inSampleSize = 1
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            var maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxSide / inSampleSize > limit) inSampleSize *= 2
        }
        val decodeOptions = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
        val decoded = try {
            resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOptions)
            }
        } catch (t: Throwable) {
            null
        } ?: return null

        val orientation = try {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (t: Throwable) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val oriented = applyExifOrientation(decoded, orientation)
        return limitBitmapSize(oriented, limit)
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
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
            return rotated
        }
        return bitmap
    }

    private fun limitBitmapSize(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide <= maxDimension) return bitmap
        val scale = maxDimension.toFloat() / maxSide
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    /** 普通滤镜（非 LUT）的颜色矩阵；原图或 LUT 滤镜返回 null。拍照处理与实时预览共用这一份定义。 */
    fun colorMatrixFor(filter: Filter): ColorMatrix? {
        val matrix = ColorMatrix()
        when (filter) {
            Filter.NONE, Filter.APPLE_LOG2, Filter.MI_FANHUA -> return null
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
            Filter.FILM -> matrix.set(
                floatArrayOf(
                    0.38f, 0.62f, 0.10f, 0f, 12f,
                    0.32f, 0.62f, 0.10f, 0f, 8f,
                    0.26f, 0.50f, 0.18f, 0f, 6f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            Filter.TEAL_ORANGE -> matrix.set(
                floatArrayOf(
                    1.15f, -0.05f, -0.10f, 0f, 4f,
                    0.04f, 1.00f, 0.02f, 0f, 0f,
                    -0.15f, 0.05f, 1.20f, 0f, 8f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            Filter.NEGATIVE -> matrix.set(
                floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f,
                    0f, -1f, 0f, 0f, 255f,
                    0f, 0f, -1f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        }
        return matrix
    }

    /**
     * 应用滤镜：.cube 滤镜走 3D LUT，其余走 ColorMatrix；强度 0~1 会与原图混合。
     * 原图为 NONE 或强度为 0 时直接返回原图。
     */
    fun applyFilter(
        context: Context,
        source: Bitmap,
        filter: Filter,
        strength: Float = 1f
    ): Bitmap {
        val amount = strength.coerceIn(0f, 1f)
        if (filter == Filter.NONE || amount <= 0f) return source

        filter.lutAsset?.let { asset ->
            return applyLut(source, LutLoader.load(context, asset), amount)
        }

        val matrix = colorMatrixFor(filter) ?: return source

        val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(matrix)
            alpha = if (amount >= 1f) 255 else (amount * 255f + 0.5f).toInt()
        }
        if (amount < 1f) {
            // 先铺原图，再按强度叠加上色后的图，得到原图与滤镜结果的混合
            canvas.drawBitmap(source, 0f, 0f, null)
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return result
    }

    /**
     * 用 3D LUT 处理整张位图（三线性插值），并按 strength 与原图混合。
     * 按行分带处理，避免一次分配整张图的像素数组。
     */
    fun applyLut(source: Bitmap, lut: Lut3D, strength: Float = 1f): Bitmap {
        val amount = strength.coerceIn(0f, 1f)
        if (amount <= 0f) return source
        val w = source.width
        val h = source.height
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

        val n = lut.size
        val n2 = n * n
        val maxIdx = n - 1
        val range = (lut.domainMax - lut.domainMin).let { if (it == 0f) 1f else it }
        val table = lut.table

        // 预先为每个 8bit 通道值计算好 LUT 坐标与插值系数
        val idx0 = IntArray(256)
        val idx1 = IntArray(256)
        val frac = FloatArray(256)
        for (v in 0..255) {
            val t = (((v / 255f) - lut.domainMin) / range).coerceIn(0f, 1f)
            val pos = t * maxIdx
            val i0 = pos.toInt().coerceAtMost(maxIdx)
            idx0[v] = i0
            idx1[v] = if (i0 < maxIdx) i0 + 1 else maxIdx
            frac[v] = pos - i0
        }

        val bandRows = 32
        val pixels = IntArray(w * minOf(bandRows, h))
        var y = 0
        while (y < h) {
            val rows = minOf(bandRows, h - y)
            val count = w * rows
            source.getPixels(pixels, 0, w, 0, y, w, rows)

            var i = 0
            while (i < count) {
                val c = pixels[i]
                val rb = (c shr 16) and 0xFF
                val gb = (c shr 8) and 0xFF
                val bb = c and 0xFF

                val r0 = idx0[rb]
                val r1 = idx1[rb]
                val dr = frac[rb]
                val g0 = idx0[gb]
                val g1 = idx1[gb]
                val dg = frac[gb]
                val b0 = idx0[bb]
                val b1 = idx1[bb]
                val db = frac[bb]

                val i000 = (b0 * n2 + g0 * n + r0) * 3
                val rOff = (r1 - r0) * 3
                val gOff = (g1 - g0) * n * 3
                val bOff = (b1 - b0) * n2 * 3
                val i100 = i000 + rOff
                val i010 = i000 + gOff
                val i110 = i010 + rOff
                val i001 = i000 + bOff
                val i101 = i001 + rOff
                val i011 = i001 + gOff
                val i111 = i011 + rOff

                // R 通道
                var a00 = table[i000] + (table[i100] - table[i000]) * dr
                var a10 = table[i010] + (table[i110] - table[i010]) * dr
                var a01 = table[i001] + (table[i101] - table[i001]) * dr
                var a11 = table[i011] + (table[i111] - table[i011]) * dr
                var c00 = a00 + (a10 - a00) * dg
                var c01 = a01 + (a11 - a01) * dg
                val rv = c00 + (c01 - c00) * db

                // G 通道
                a00 = table[i000 + 1] + (table[i100 + 1] - table[i000 + 1]) * dr
                a10 = table[i010 + 1] + (table[i110 + 1] - table[i010 + 1]) * dr
                a01 = table[i001 + 1] + (table[i101 + 1] - table[i001 + 1]) * dr
                a11 = table[i011 + 1] + (table[i111 + 1] - table[i011 + 1]) * dr
                c00 = a00 + (a10 - a00) * dg
                c01 = a01 + (a11 - a01) * dg
                val gv = c00 + (c01 - c00) * db

                // B 通道
                a00 = table[i000 + 2] + (table[i100 + 2] - table[i000 + 2]) * dr
                a10 = table[i010 + 2] + (table[i110 + 2] - table[i010 + 2]) * dr
                a01 = table[i001 + 2] + (table[i101 + 2] - table[i001 + 2]) * dr
                a11 = table[i011 + 2] + (table[i111 + 2] - table[i011 + 2]) * dr
                c00 = a00 + (a10 - a00) * dg
                c01 = a01 + (a11 - a01) * dg
                val bv = c00 + (c01 - c00) * db

                val lutR = rv.coerceIn(0f, 1f) * 255f
                val lutG = gv.coerceIn(0f, 1f) * 255f
                val lutB = bv.coerceIn(0f, 1f) * 255f

                // strength < 1 时与原图线性混合，0% 就是原图
                val outR = if (amount >= 1f) lutR else rb.toFloat() + (lutR - rb.toFloat()) * amount
                val outG = if (amount >= 1f) lutG else gb.toFloat() + (lutG - gb.toFloat()) * amount
                val outB = if (amount >= 1f) lutB else bb.toFloat() + (lutB - bb.toFloat()) * amount

                val ri = (outR + 0.5f).toInt().coerceIn(0, 255)
                val gi = (outG + 0.5f).toInt().coerceIn(0, 255)
                val bi = (outB + 0.5f).toInt().coerceIn(0, 255)
                val alpha = c and -0x1000000
                pixels[i] = alpha or (ri shl 16) or (gi shl 8) or bi
                i++
            }

            result.setPixels(pixels, 0, w, 0, y, w, rows)
            y += rows
        }
        return result
    }

    /**
     * 绘制水印文字（可多行，例如时间 + 自定义文字）。
     * [position]：0 左下、1 右下、2 左上、3 右上；[sizeScale] 字号倍数（0.5~2）；[alpha] 不透明度 0~1。
     */
    fun drawWatermark(
        source: Bitmap,
        lines: List<String>,
        position: Int = 0,
        sizeScale: Float = 1f,
        alpha: Float = 1f
    ): Bitmap {
        if (lines.isEmpty()) return source
        val result = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
        val canvas = Canvas(result)

        val textSize = maxOf(result.width / 30f, 24f) * sizeScale.coerceIn(0.3f, 3f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            this.alpha = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            isFakeBoldText = true
            setShadowLayer(textSize / 8f, 0f, textSize / 16f, Color.BLACK)
        }

        val pad = result.width / 30f
        val lineHeight = textSize * 1.3f
        val rightAligned = position == 1 || position == 3
        val topAligned = position == 2 || position == 3
        var baseline = if (topAligned) {
            pad + textSize
        } else {
            result.height - pad - (lines.size - 1) * lineHeight
        }
        for (line in lines) {
            val x = if (rightAligned) {
                (result.width - pad - paint.measureText(line)).coerceAtLeast(pad)
            } else {
                pad
            }
            canvas.drawText(line, x, baseline, paint)
            baseline += lineHeight
        }
        return result
    }

    /** 把图片居中裁成 1:1 正方形（画幅比例切到 1:1 时使用）。 */
    fun cropCenterSquare(source: Bitmap): Bitmap {
        val side = minOf(source.width, source.height)
        if (side == source.width && side == source.height) return source
        val x = (source.width - side) / 2
        val y = (source.height - side) / 2
        return Bitmap.createBitmap(source, x, y, side, side)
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
