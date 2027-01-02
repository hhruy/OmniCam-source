package com.example.omnicam

import android.content.Context
import android.graphics.ColorMatrix
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap

/**
 * 实时滤镜预览用的色彩矩阵（叠在取景器图层上，见 MainActivity.applyPreviewFilter）。
 *
 * - 普通滤镜直接复用 ImageProcessor 的颜色矩阵，强度按与原图的插值系数向单位矩阵靠拢；
 * - 3D LUT 无法用矩阵精确表达，这里从 LUT 表用最小二乘法拟合一个仿射色彩矩阵做近似预览；
 *   成片仍由 ImageProcessor 用完整 LUT 处理。
 */
object PreviewFilter {

    private val IDENTITY = floatArrayOf(
        1f, 0f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f, 0f,
        0f, 0f, 1f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f
    )

    private val lutFits = ConcurrentHashMap<String, ColorMatrix>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val failed = ConcurrentHashMap.newKeySet<String>()

    /**
     * 当前滤镜在 [strength]（0~1）强度下用于预览的色彩矩阵；原图、强度为 0 或 LUT 近似矩阵尚未算好时返回 null。
     */
    fun colorMatrixFor(filter: Filter, strength: Float): ColorMatrix? {
        val amount = strength.coerceIn(0f, 1f)
        if (filter == Filter.NONE || amount <= 0f) return null
        val base = if (filter.lutAsset != null) {
            lutFits[filter.lutAsset] ?: return null
        } else {
            ImageProcessor.colorMatrixFor(filter) ?: return null
        }
        return blendWithIdentity(base, amount)
    }

    /** 后台解析 LUT 并拟合近似矩阵；完成后在主线程回调 [onReady]（已算过则直接回调）。 */
    fun warmUpLut(context: Context, filter: Filter, onReady: () -> Unit) {
        val asset = filter.lutAsset ?: return
        if (lutFits.containsKey(asset)) {
            onReady()
            return
        }
        // 解析失败的不再重试，避免回调里再次触发计算而循环
        if (failed.contains(asset)) return
        if (!pending.add(asset)) return
        val appContext = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            try {
                val fit = fitAffine(LutLoader.load(appContext, asset))
                if (fit != null) lutFits[asset] = fit else failed.add(asset)
            } catch (_: Throwable) {
                failed.add(asset)
            } finally {
                mainHandler.post {
                    pending.remove(asset)
                    onReady()
                }
            }
        }.start()
    }

    /** M(a) = (1 - a) * I + a * M，使预览强度与原图混合的效果一致。 */
    private fun blendWithIdentity(base: ColorMatrix, amount: Float): ColorMatrix {
        val b = base.array
        val out = FloatArray(20)
        for (i in out.indices) {
            out[i] = IDENTITY[i] * (1f - amount) + b[i] * amount
        }
        return ColorMatrix(out)
    }

    /**
     * 把 LUT 输出曲面拟合为仿射变换：out_c = a*r + b*g + c*b + d（最小二乘）。
     * 仅支持域为 0~1 的 LUT，其它情况返回 null（预览保持原样，成片照常使用 LUT）。
     */
    private fun fitAffine(lut: Lut3D): ColorMatrix? {
        if (lut.domainMin != 0f || lut.domainMax != 1f) return null
        val n = lut.size
        val max = (n - 1).coerceAtLeast(1)
        val table = lut.table

        val ata = Array(4) { DoubleArray(4) }
        val aty = Array(3) { DoubleArray(4) }
        val x = DoubleArray(4)
        for (bi in 0 until n) {
            val bIn = bi.toDouble() / max
            for (gi in 0 until n) {
                val gIn = gi.toDouble() / max
                for (ri in 0 until n) {
                    x[0] = ri.toDouble() / max
                    x[1] = gIn
                    x[2] = bIn
                    x[3] = 1.0
                    val base = ((bi * n + gi) * n + ri) * 3
                    for (i in 0 until 4) {
                        for (j in 0 until 4) ata[i][j] += x[i] * x[j]
                        aty[0][i] += x[i] * table[base]
                        aty[1][i] += x[i] * table[base + 1]
                        aty[2][i] += x[i] * table[base + 2]
                    }
                }
            }
        }

        val out = FloatArray(20)
        for (c in 0 until 3) {
            val coef = solve4(ata, aty[c]) ?: return null
            out[c * 5] = coef[0].toFloat()
            out[c * 5 + 1] = coef[1].toFloat()
            out[c * 5 + 2] = coef[2].toFloat()
            out[c * 5 + 4] = (coef[3] * 255.0).toFloat()
        }
        out[18] = 1f
        return ColorMatrix(out)
    }

    /** 列主元高斯消元解 4 元线性方程组，奇异时返回 null。 */
    private fun solve4(matrix: Array<DoubleArray>, rhs: DoubleArray): DoubleArray? {
        val a = Array(4) { i -> DoubleArray(5) { j -> if (j < 4) matrix[i][j] else rhs[i] } }
        for (col in 0 until 4) {
            var pivot = col
            for (row in col + 1 until 4) {
                if (kotlin.math.abs(a[row][col]) > kotlin.math.abs(a[pivot][col])) pivot = row
            }
            if (kotlin.math.abs(a[pivot][col]) < 1e-12) return null
            val tmp = a[col]
            a[col] = a[pivot]
            a[pivot] = tmp
            val div = a[col][col]
            for (j in col until 5) a[col][j] /= div
            for (row in 0 until 4) {
                if (row == col) continue
                val factor = a[row][col]
                if (factor == 0.0) continue
                for (j in col until 5) a[row][j] -= factor * a[col][j]
            }
        }
        return DoubleArray(4) { a[it][4] }
    }
}
