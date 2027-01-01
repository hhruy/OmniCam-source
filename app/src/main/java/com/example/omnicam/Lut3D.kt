package com.example.omnicam

import android.content.Context
import java.io.BufferedReader
import java.util.StringTokenizer

/** 一个解析后的 3D LUT（.cube 文件）。table 按 R、G、B 交错存储，共 size^3 * 3 个 float。 */
class Lut3D(
    val size: Int,
    val domainMin: Float,
    val domainMax: Float,
    val table: FloatArray
)

object LutLoader {

    private val cache = HashMap<String, Lut3D>()

    /** 从 assets 加载 LUT，并缓存起来，避免每次拍照重复解析。 */
    @Synchronized
    fun load(context: Context, assetPath: String): Lut3D {
        cache[assetPath]?.let { return it }
        val lut = context.assets.open(assetPath).bufferedReader().use { reader ->
            parse(reader)
        }
        cache[assetPath] = lut
        return lut
    }

    /**
     * 解析 Adobe .cube 3D LUT。
     * 支持 TITLE / LUT_3D_SIZE / DOMAIN_MIN / DOMAIN_MAX / LUT_3D_INPUT_RANGE 以及 # 注释。
     * 数据顺序遵循 .cube 规范：红色变化最快，其次绿色，最后蓝色。
     */
    fun parse(reader: BufferedReader): Lut3D {
        var size = 0
        var domainMin = 0f
        var domainMax = 1f
        var table: FloatArray? = null
        var index = 0

        var firstLine = true
        var line: String? = reader.readLine()
        while (line != null) {
            var s = line.trim()
            if (firstLine) {
                // 有些 .cube 文件带 UTF-8 BOM，需要先去掉再识别 TITLE / LUT_3D_SIZE
                s = s.removePrefix("\uFEFF").trim()
                firstLine = false
            }
            if (s.isEmpty() || s.startsWith("#")) {
                line = reader.readLine()
                continue
            }

            if (s.startsWith("TITLE") ||
                s.startsWith("LUT_") ||
                s.startsWith("DOMAIN_MIN") ||
                s.startsWith("DOMAIN_MAX")
            ) {
                val st = StringTokenizer(s)
                val key = st.nextToken()
                when (key) {
                    "LUT_3D_SIZE" -> {
                        size = st.nextToken().toInt()
                        table = FloatArray(size * size * size * 3)
                    }
                    "DOMAIN_MIN" -> domainMin = st.nextToken().toFloat()
                    "DOMAIN_MAX" -> domainMax = st.nextToken().toFloat()
                    "LUT_3D_INPUT_RANGE" -> {
                        domainMin = st.nextToken().toFloat()
                        domainMax = st.nextToken().toFloat()
                    }
                    "LUT_1D_SIZE" -> throw IllegalArgumentException("Unsupported 1D LUT")
                    "TITLE" -> {}
                    "LUT_3D_SIZE_IRRATIONAL" -> throw IllegalArgumentException("Unsupported LUT header")
                    else -> {}
                }
                line = reader.readLine()
                continue
            }

            val target = table
                ?: throw IllegalArgumentException("LUT data appears before LUT_3D_SIZE")
            val st = StringTokenizer(s)
            if (st.countTokens() >= 3) {
                val r = st.nextToken().toFloat()
                val g = st.nextToken().toFloat()
                val b = st.nextToken().toFloat()
                if (index + 2 >= target.size) {
                    throw IllegalArgumentException("LUT data has more entries than expected")
                }
                target[index++] = r
                target[index++] = g
                target[index++] = b
            }
            line = reader.readLine()
        }

        val target = table
        if (size <= 1 || target == null) {
            throw IllegalArgumentException("Invalid LUT: missing LUT_3D_SIZE")
        }
        if (index != target.size) {
            throw IllegalArgumentException("LUT data entries mismatch: got ${index / 3}, expected ${target.size / 3}")
        }
        return Lut3D(size, domainMin, domainMax, target)
    }
}
