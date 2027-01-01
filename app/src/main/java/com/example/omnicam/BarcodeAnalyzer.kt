package com.example.omnicam

import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CameraX 图像分析器：用 ML Kit 识别二维码 / 条形码。
 * 识别到第一个码后自动暂停，避免同一结果反复弹出；用户关闭结果后调用 resume() 继续。
 */
class BarcodeAnalyzer(private val onBarcode: (Barcode) -> Unit) : ImageAnalysis.Analyzer {

    private val scanner = BarcodeScanning.getClient(scannerOptions())

    @Volatile
    var paused: Boolean = false

    private val busy = AtomicBoolean(false)
    private var lastRawValue: String? = null
    private var lastTriggeredAt = 0L

    override fun analyze(imageProxy: ImageProxy) {
        if (paused || !busy.compareAndSet(false, true)) {
            imageProxy.close()
            return
        }
        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            busy.set(false)
            imageProxy.close()
            return
        }
        val inputImage = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        try {
            scanner.process(inputImage)
                .addOnSuccessListener { barcodes ->
                    val barcode = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }
                    if (barcode != null && !paused) {
                        val value = barcode.rawValue
                        val now = SystemClock.elapsedRealtime()
                        val isRepeat = value != null &&
                            value == lastRawValue &&
                            now - lastTriggeredAt < SAME_CODE_COOLDOWN_MS
                        if (!isRepeat) {
                            lastRawValue = value
                            lastTriggeredAt = now
                            paused = true
                            onBarcode(barcode)
                        }
                    }
                }
                .addOnCompleteListener {
                    busy.set(false)
                    imageProxy.close()
                }
        } catch (t: Throwable) {
            // 切换摄像头/模式时 scanner 可能刚好被关闭，避免崩溃
            busy.set(false)
            imageProxy.close()
        }
    }

    fun resume() {
        paused = false
    }

    companion object {
        // 同一个码被识别后，短时间内不再重复弹出（避免关闭弹窗后立刻再次弹出）
        private const val SAME_CODE_COOLDOWN_MS = 1500L

        /** 相机扫码和相册识码共用同一套码制配置。 */
        fun scannerOptions(): BarcodeScannerOptions = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(
                Barcode.FORMAT_QR_CODE,
                Barcode.FORMAT_CODE_128,
                Barcode.FORMAT_CODE_39,
                Barcode.FORMAT_CODE_93,
                Barcode.FORMAT_EAN_13,
                Barcode.FORMAT_EAN_8,
                Barcode.FORMAT_UPC_A,
                Barcode.FORMAT_UPC_E,
                Barcode.FORMAT_DATA_MATRIX,
                Barcode.FORMAT_PDF417
            )
            .build()
    }

    fun close() {
        // 先禁止回调，避免关闭过程中仍在途的识别结果再弹出一次
        paused = true
        scanner.close()
    }
}
