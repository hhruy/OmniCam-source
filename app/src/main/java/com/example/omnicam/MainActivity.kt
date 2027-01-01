package com.example.omnicam

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Size
import android.view.Surface
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.example.omnicam.databinding.ActivityMainBinding
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.mlkit.vision.barcode.common.Barcode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private enum class Mode { PHOTO, SCAN, DOC }

    private lateinit var binding: ActivityMainBinding
    private lateinit var analysisExecutor: ExecutorService

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var analyzer: BarcodeAnalyzer? = null

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var mode = Mode.PHOTO
    private var flashOn = false
    private var hasFlash = false
    private var currentFilter = Filter.NONE
    private var watermarkEnabled = false
    private var watermarkText = ""
    private var cameraRequested = false
    private var docScanInProgress = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                binding.permissionLayout.isVisible = false
                startCamera()
            } else {
                showPermissionLayout()
            }
        }

    private val docScanLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            handleDocumentScanResult(result.resultCode, result.data)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        analysisExecutor = Executors.newSingleThreadExecutor()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnGrantPermission.setOnClickListener {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
        binding.modePhoto.setOnClickListener { setMode(Mode.PHOTO) }
        binding.modeScan.setOnClickListener { setMode(Mode.SCAN) }
        binding.modeDoc.setOnClickListener { setMode(Mode.DOC) }
        binding.btnCapture.setOnClickListener {
            when (mode) {
                Mode.PHOTO -> capturePhoto()
                Mode.SCAN -> {}
                Mode.DOC -> launchDocumentScanner()
            }
        }
        binding.btnFlip.setOnClickListener { switchCamera() }
        binding.btnFlash.setOnClickListener { toggleFlash() }
        binding.btnFilter.setOnClickListener { showFilterDialog() }
        binding.btnWatermark.setOnClickListener { showWatermarkDialog() }
        binding.thumbnail.setOnClickListener {
            lastPhotoUri()?.let { openUri(it) }
        }

        updateModeUi()
        updateWatermarkUi()
        if (hasCameraPermission()) {
            startCamera()
        } else {
            showPermissionLayout()
        }
        loadThumbnail()
    }

    override fun onResume() {
        super.onResume()
        // 用户可能刚从系统设置里打开相机权限，回来后自动启动相机
        if (hasCameraPermission() && cameraProvider == null) {
            binding.permissionLayout.isVisible = false
            startCamera()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        analyzer?.close()
        analyzer = null
        cameraProvider?.unbindAll()
        analysisExecutor.shutdown()
    }

    // ---------------------------------------------------------------- 相机与权限

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun showPermissionLayout() {
        binding.permissionLayout.isVisible = true
    }

    private fun startCamera() {
        if (cameraRequested) return
        cameraRequested = true
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraRequested = false
            if (isDestroyed) return@addListener
            try {
                cameraProvider = future.get()
                bindUseCases()
            } catch (t: Throwable) {
                toast(getString(R.string.camera_start_failed, t.message ?: t.javaClass.simpleName))
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindUseCases() {
        val provider = cameraProvider ?: return

        // 先确认要用的摄像头存在，再解绑旧的，避免"解绑后绑定失败导致黑屏"
        var selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        if (!provider.hasCamera(selector)) {
            val fallback = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            selector = CameraSelector.Builder().requireLensFacing(fallback).build()
            if (!provider.hasCamera(selector)) {
                toast(getString(R.string.camera_start_failed, "没有可用的摄像头"))
                return
            }
            lensFacing = fallback
            toast(R.string.no_other_camera)
        }

        provider.unbindAll()
        imageAnalysis?.clearAnalyzer()
        analyzer?.close()
        analyzer = null
        imageAnalysis = null

        val preview = Preview.Builder().build()
        preview.setSurfaceProvider(binding.previewView.surfaceProvider)

        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
        capture.targetRotation = binding.previewView.display?.rotation ?: Surface.ROTATION_0
        imageCapture = capture

        val useCases = mutableListOf<UseCase>(preview, capture)

        if (mode == Mode.SCAN) {
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            val newAnalyzer = BarcodeAnalyzer { barcode -> onBarcodeScanned(barcode) }
            analysis.setAnalyzer(analysisExecutor, newAnalyzer)
            imageAnalysis = analysis
            analyzer = newAnalyzer
            useCases.add(analysis)
        }

        try {
            camera = provider.bindToLifecycle(this, selector, *useCases.toTypedArray())
            hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
            updateFlashState()
        } catch (t: Throwable) {
            toast(getString(R.string.camera_start_failed, t.message ?: t.javaClass.simpleName))
        }
    }

    private fun switchCamera() {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        if (cameraProvider != null) bindUseCases()
    }

    private fun toggleFlash() {
        flashOn = !flashOn
        updateFlashState()
    }

    private fun updateFlashState() {
        binding.btnFlash.isEnabled = hasFlash
        binding.btnFlash.text = when {
            !hasFlash -> getString(R.string.no_flash)
            flashOn -> getString(R.string.flash_on)
            else -> getString(R.string.flash_off)
        }
        val capture = imageCapture ?: return
        capture.flashMode = if (flashOn && hasFlash) {
            ImageCapture.FLASH_MODE_ON
        } else {
            ImageCapture.FLASH_MODE_OFF
        }
    }

    // ---------------------------------------------------------------- 模式与界面

    private fun setMode(newMode: Mode) {
        if (mode == newMode) {
            updateModeUi()
            return
        }
        mode = newMode
        updateModeUi()
        if (cameraProvider != null) bindUseCases()
    }

    private fun updateModeUi() {
        binding.scanOverlay.isVisible = mode == Mode.SCAN
        binding.actionRow.isVisible = mode == Mode.PHOTO
        binding.btnCapture.isVisible = mode != Mode.SCAN
        binding.btnCapture.text = if (mode == Mode.DOC) {
            getString(R.string.scan_document)
        } else {
            getString(R.string.capture)
        }
        binding.btnFlash.isVisible = mode != Mode.SCAN
        binding.modePhoto.alpha = if (mode == Mode.PHOTO) 1f else 0.5f
        binding.modeScan.alpha = if (mode == Mode.SCAN) 1f else 0.5f
        binding.modeDoc.alpha = if (mode == Mode.DOC) 1f else 0.5f
        if (mode == Mode.SCAN) analyzer?.resume()
    }

    private fun updateWatermarkUi() {
        binding.btnWatermark.text = if (watermarkEnabled) {
            getString(R.string.watermark_on)
        } else {
            getString(R.string.watermark_off)
        }
        binding.btnFilter.text = getString(R.string.filter_label, currentFilter.label)
    }

    // ---------------------------------------------------------------- 拍照

    private fun capturePhoto() {
        val capture = imageCapture
        if (capture == null) {
            toast(getString(R.string.capture_failed, "相机未就绪"))
            return
        }
        val file = File(cacheDir, "capture_${System.currentTimeMillis()}.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    // 在开始处理前把滤镜/水印设置固定下来，避免处理过程中用户修改设置导致结果不一致
                    val filter = currentFilter
                    val wmEnabled = watermarkEnabled
                    val wmText = watermarkText
                    if (filter.lutAsset != null || wmEnabled) toast(R.string.saving)
                    lifecycleScope.launch {
                        try {
                            val uri = withContext(Dispatchers.IO) {
                                processAndSave(file, filter, wmEnabled, wmText)
                            }
                            if (uri != null) {
                                saveLastPhotoUri(uri)
                                updateThumbnail(uri)
                                toast(getString(R.string.saved_to_gallery))
                            } else {
                                toast(getString(R.string.save_failed))
                            }
                        } catch (t: Throwable) {
                            toast(
                                getString(
                                    R.string.capture_failed,
                                    t.message ?: t.javaClass.simpleName
                                )
                            )
                        } finally {
                            file.delete()
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    file.delete()
                    toast(
                        getString(
                            R.string.capture_failed,
                            exception.message ?: exception.javaClass.simpleName
                        )
                    )
                }
            }
        )
    }

    private fun processAndSave(
        file: File,
        filter: Filter,
        wmEnabled: Boolean,
        wmText: String
    ): Uri? {
        val decoded = ImageProcessor.decodeWithRotation(file.absolutePath) ?: return null
        var result = ImageProcessor.applyFilter(this, decoded, filter)
        if (result !== decoded) decoded.recycle()
        if (wmEnabled) {
            val lines = mutableListOf<String>()
            lines.add(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date()))
            if (wmText.isNotBlank()) {
                // 自定义水印支持换行，逐行绘制
                wmText.split('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { lines.add(it) }
            }
            val watermarked = ImageProcessor.drawWatermark(result, lines)
            if (watermarked !== result) result.recycle()
            result = watermarked
        }
        val name = "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        return try {
            ImageProcessor.saveBitmapToGallery(this, result, name)
        } finally {
            result.recycle()
        }
    }

    private fun showFilterDialog() {
        val filters = Filter.values()
        val labels = filters.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_filter)
            .setSingleChoiceItems(labels, currentFilter.ordinal) { dialog, which ->
                currentFilter = filters[which]
                updateWatermarkUi()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showWatermarkDialog() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }
        val enableSwitch = Switch(this).apply {
            text = getString(R.string.watermark_switch)
            isChecked = watermarkEnabled
        }
        val editText = EditText(this).apply {
            hint = getString(R.string.watermark_hint)
            setText(watermarkText)
        }
        container.addView(enableSwitch)
        container.addView(
            editText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        AlertDialog.Builder(this)
            .setTitle(R.string.watermark_title)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                watermarkEnabled = enableSwitch.isChecked
                watermarkText = editText.text.toString().trim()
                updateWatermarkUi()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------------------------------------------------------------- 扫码

    private fun onBarcodeScanned(barcode: Barcode) {
        if (isFinishing || isDestroyed) return
        val value = barcode.rawValue
        if (mode != Mode.SCAN || value == null) {
            // 分析器识别后会自动暂停，这里确保异常情况下也能继续扫描
            resumeScanning()
            return
        }
        val isUrl = value.startsWith("http://") || value.startsWith("https://")

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.scan_result_title)
            .setMessage(value)
            .setPositiveButton(R.string.copy) { _, _ ->
                copyToClipboard(value)
                resumeScanning()
            }
            .setNeutralButton(R.string.continue_scan) { _, _ -> resumeScanning() }
            .setOnCancelListener { resumeScanning() }
        if (isUrl) {
            builder.setNegativeButton(R.string.open_link) { _, _ ->
                openUri(Uri.parse(value))
                resumeScanning()
            }
        } else {
            builder.setNegativeButton(R.string.close) { _, _ -> resumeScanning() }
        }
        builder.show()
    }

    private fun resumeScanning() {
        analyzer?.resume()
    }

    private fun copyToClipboard(text: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
        toast(R.string.copied)
    }

    private fun openUri(uri: Uri) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (t: Throwable) {
            toast(R.string.open_link_failed)
        }
    }

    // ---------------------------------------------------------------- 文档扫描

    private fun launchDocumentScanner() {
        if (docScanInProgress) return
        docScanInProgress = true

        try {
            val options = GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(true)
                .setPageLimit(20)
                .setResultFormats(
                    GmsDocumentScannerOptions.RESULT_FORMAT_JPEG,
                    GmsDocumentScannerOptions.RESULT_FORMAT_PDF
                )
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .build()
            val scanner = GmsDocumentScanning.getClient(options)
            scanner.getStartScanIntent(this)
                .addOnSuccessListener { intentSender ->
                    try {
                        docScanLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                    } catch (t: Throwable) {
                        docScanInProgress = false
                        toast(getString(R.string.document_start_failed, t.message ?: t.javaClass.simpleName))
                        // 没有 Google Play 服务的设备上退回普通拍照保存
                        capturePhoto()
                    }
                }
                .addOnFailureListener { e ->
                    docScanInProgress = false
                    toast(getString(R.string.document_start_failed, e.message ?: ""))
                    // 没有 Google Play 服务的设备上退回普通拍照保存
                    capturePhoto()
                }
        } catch (t: Throwable) {
            // getClient 在个别设备上可能同步抛异常，同样退回普通拍照
            docScanInProgress = false
            toast(getString(R.string.document_start_failed, t.message ?: t.javaClass.simpleName))
            capturePhoto()
        }
    }

    private fun handleDocumentScanResult(resultCode: Int, data: Intent?) {
        docScanInProgress = false
        if (resultCode != RESULT_OK || data == null) return

        val scanResult = try {
            GmsDocumentScanningResult.fromActivityResultIntent(data)
        } catch (t: Throwable) {
            toast(R.string.document_failed)
            return
        }
        if (scanResult == null) {
            toast(R.string.document_failed)
            return
        }

        val pages = scanResult.pages ?: emptyList()
        val pdfUri: Uri? = scanResult.pdf?.uri
        if (pages.isEmpty() && pdfUri == null) {
            toast(R.string.document_empty)
            return
        }

        lifecycleScope.launch {
            try {
                val (savedPages, pdfSaved) = withContext(Dispatchers.IO) {
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    var count = 0
                    pages.forEachIndexed { index, page ->
                        val src = page.imageUri
                        if (src != null) {
                            val name = "DOC_${stamp}_${index + 1}.jpg"
                            if (ImageProcessor.copyUriToGallery(this@MainActivity, src, name)) {
                                count++
                            }
                        }
                    }
                    val pdfOk = if (pdfUri != null) {
                        ImageProcessor.copyUriToDownloads(
                            this@MainActivity,
                            pdfUri,
                            "DOC_${stamp}.pdf"
                        )
                    } else {
                        false
                    }
                    count to pdfOk
                }
                when {
                    pdfSaved && savedPages > 0 ->
                        toast(getString(R.string.document_saved_with_pdf, savedPages))
                    pdfSaved -> toast(R.string.document_pdf_saved)
                    savedPages > 0 -> toast(getString(R.string.document_saved, savedPages))
                    else -> toast(R.string.document_save_failed)
                }
            } catch (t: Throwable) {
                toast(R.string.document_save_failed)
            }
        }
    }

    // ---------------------------------------------------------------- 缩略图

    private fun saveLastPhotoUri(uri: Uri) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_LAST_PHOTO, uri.toString())
            .apply()
    }

    private fun lastPhotoUri(): Uri? =
        getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_LAST_PHOTO, null)
            ?.let { Uri.parse(it) }

    private fun loadThumbnail() {
        val uri = lastPhotoUri() ?: return
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { loadThumbnailBitmap(uri) }
            if (bitmap != null) binding.thumbnail.setImageBitmap(bitmap)
        }
    }

    private fun updateThumbnail(uri: Uri) {
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { loadThumbnailBitmap(uri) }
            if (bitmap != null) binding.thumbnail.setImageBitmap(bitmap)
        }
    }

    private fun loadThumbnailBitmap(uri: Uri): android.graphics.Bitmap? = try {
        contentResolver.loadThumbnail(uri, Size(200, 200), null)
    } catch (t: Throwable) {
        null
    }

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val PREFS = "omnicam_prefs"
        private const val KEY_LAST_PHOTO = "last_photo_uri"
    }
}
