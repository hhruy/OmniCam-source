package com.example.omnicam

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Size
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatRadioButton
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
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
import com.google.android.material.snackbar.Snackbar
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    private var filterStrength = 100
    private var watermarkEnabled = false
    private var watermarkText = ""
    private var gridEnabled = false
    private var timerSeconds = 0

    private var cameraRequested = false
    private var docScanInProgress = false
    private var activityResumed = false
    private var photoProcessing = false

    private var countdownJob: Job? = null
    private var zoomHintJob: Job? = null

    private var pinchZoomRatio = 1f
    private var pinchMinZoomRatio = 1f
    private var pinchMaxZoomRatio = 1f
    private var multiTouchGesture = false
    // ---------------------------------------------------------------- 手势与传感器

    private val scaleGestureDetector by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                val state = camera?.cameraInfo?.zoomState?.value ?: return false
                pinchZoomRatio = state.zoomRatio
                pinchMinZoomRatio = state.minZoomRatio
                pinchMaxZoomRatio = state.maxZoomRatio
                return pinchMaxZoomRatio > pinchMinZoomRatio
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val cam = camera ?: return false
                val newRatio = (pinchZoomRatio * detector.scaleFactor)
                    .coerceIn(pinchMinZoomRatio, pinchMaxZoomRatio)
                if (newRatio != pinchZoomRatio) {
                    pinchZoomRatio = newRatio
                    cam.cameraControl.setZoomRatio(newRatio)
                    showZoomHint(newRatio)
                }
                return true
            }
        })
    }

    private val tapGestureDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!multiTouchGesture && !scaleGestureDetector.isInProgress) {
                    focusAt(e.x, e.y)
                }
                return true
            }
        })
    }

    // ---------------------------------------------------------------- ActivityResult 回调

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

    private val pickImageLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            onGalleryImagePicked(uri)
        }

    // ---------------------------------------------------------------- 生命周期

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        analysisExecutor = Executors.newSingleThreadExecutor()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        loadSettings()

        binding.btnGrantPermission.setOnClickListener {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
        binding.modePhoto.setOnClickListener { setMode(Mode.PHOTO) }
        binding.modeScan.setOnClickListener { setMode(Mode.SCAN) }
        binding.modeDoc.setOnClickListener { setMode(Mode.DOC) }
        binding.btnCapture.setOnClickListener { onCaptureClicked() }
        binding.btnFlip.setOnClickListener { switchCamera() }
        binding.btnFlash.setOnClickListener { toggleFlash() }
        binding.btnFilter.setOnClickListener { showFilterDialog() }
        binding.btnWatermark.setOnClickListener { showWatermarkDialog() }
        binding.btnGrid.setOnClickListener { toggleGrid() }
        binding.btnMore.setOnClickListener { toggleMorePanel() }
        binding.btnTimer.setOnClickListener { showTimerDialog() }
        binding.btnGalleryScan.setOnClickListener { pickImageForScan() }
        binding.btnHistory.setOnClickListener { showScanHistoryDialog() }
        binding.btnShare.setOnClickListener { shareLastPhoto() }
        binding.btnStatusInfo.setOnClickListener { showCameraInfoDialog() }
        binding.countdownOverlay.setOnClickListener { cancelCountdown() }
        binding.thumbnail.setOnClickListener {
            lastPhotoUri()?.let { openUri(it) }
        }
        setupPreviewGestures()

        updateModeUi()
        updateWatermarkUi()
        updateGridUi()
        updateShareState()
        if (hasCameraPermission()) {
            startCamera()
        } else {
            showPermissionLayout()
        }
        loadThumbnail()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        // 用户可能刚从系统设置里打开相机权限，回来后自动启动相机
        if (hasCameraPermission() && cameraProvider == null) {
            binding.permissionLayout.isVisible = false
            startCamera()
        }
    }

    override fun onPause() {
        activityResumed = false
        cancelCountdown()
        closeMorePanel()
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // 倒计时中按返回先取消倒计时；更多面板打开时先收起；否则才退出
        if (countdownJob?.isActive == true) {
            cancelCountdown()
            return
        }
        if (morePanelOpen) {
            closeMorePanel()
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        countdownJob?.cancel()
        countdownJob = null
        zoomHintJob?.cancel()
        zoomHintJob = null
        analyzer?.close()
        analyzer = null
        camera?.cameraInfo?.zoomState?.removeObservers(this)
        cameraProvider?.unbindAll()
        analysisExecutor.shutdown()
        super.onDestroy()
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

        // 先确认要用的摄像头存在，再解绑旧的，避免“解绑后绑定失败导致黑屏”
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
            // 解绑前先移除旧相机的缩放监听，避免重复绑定后回调叠加
            camera?.cameraInfo?.zoomState?.removeObservers(this)
            camera = provider.bindToLifecycle(this, selector, *useCases.toTypedArray())
            hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
            updateFlashState()
            updateStatusBadge()
            // 缩放变化时同步顶部状态牌的倍率显示
            camera?.cameraInfo?.zoomState?.observe(this) { updateStatusBadge(it.zoomRatio) }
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

    // ---------------------------------------------------------------- 图标状态工具

    /**
     * 统一设置图标按钮外观：
     * - enabled=false → 半透明灰（不可用）
     * - active=true   → 红色（功能已开启）
     * - 否则          → 白色
     */
    private fun setIconState(view: android.widget.ImageView, active: Boolean, enabled: Boolean = true) {
        val color = when {
            !enabled -> Color.parseColor("#66FFFFFF")
            active -> Color.parseColor("#FFE53935")
            else -> Color.WHITE
        }
        view.imageTintList = ColorStateList.valueOf(color)
        view.isEnabled = enabled
        view.alpha = 1f
    }

    private fun updateFlashState() {
        setIconState(binding.btnFlash, active = flashOn && hasFlash, enabled = hasFlash)
        binding.btnFlash.contentDescription = when {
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

    /** 顶部状态牌：显示当前拍照分辨率 + 变焦倍率，点击可查看完整参数。 */
    private fun updateStatusBadge(zoomRatio: Float? = null) {
        val size = imageCapture?.resolutionInfo?.resolution
        val ratio = zoomRatio ?: camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
        val badge = binding.btnStatusInfo
        badge.text = if (size != null) {
            // 例如 "12.0MP  1.0x"，分辨率按百万像素显示，更像专业相机
            val mp = (size.width.toLong() * size.height.toLong()) / 1_000_000.0
            String.format(Locale.US, "%.1fMP  %.1fx", mp, ratio)
        } else {
            String.format(Locale.US, "%.1fx", ratio)
        }
        badge.contentDescription = getString(R.string.camera_info_title)
    }

    // ---------------------------------------------------------------- 预览手势

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPreviewGestures() {
        binding.previewView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> multiTouchGesture = false
                MotionEvent.ACTION_POINTER_DOWN -> multiTouchGesture = true
            }
            scaleGestureDetector.onTouchEvent(event)
            tapGestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        showFocusRing(x, y)
        try {
            val point = binding.previewView.meteringPointFactory.createPoint(x, y)
            cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
        } catch (t: Throwable) {
            // 个别摄像头不支持对焦测光，忽略即可，不影响拍照
        }
    }

    private fun showFocusRing(x: Float, y: Float) {
        val ring = binding.focusRing
        val halfWidth = ring.layoutParams.width / 2f
        val halfHeight = ring.layoutParams.height / 2f
        ring.animate().cancel()
        // 对焦框默认是 GONE，width 为 0，所以用固定布局尺寸计算中心点
        ring.translationX = x - halfWidth
        ring.translationY = y - halfHeight
        ring.alpha = 1f
        ring.isVisible = true
        ring.animate()
            .alpha(0f)
            .setStartDelay(700L)
            .setDuration(250L)
            .withEndAction { ring.isVisible = false }
            .start()
    }

    private fun showZoomHint(ratio: Float) {
        binding.zoomIndicator.text = getString(R.string.zoom_value, ratio)
        binding.zoomIndicator.isVisible = true
        zoomHintJob?.cancel()
        zoomHintJob = lifecycleScope.launch {
            delay(1200L)
            binding.zoomIndicator.isVisible = false
        }
    }

    // ---------------------------------------------------------------- 九宫格

    private fun toggleGrid() {
        gridEnabled = !gridEnabled
        updateGridUi()
        persistSettings()
    }

    private fun updateGridUi() {
        binding.gridOverlay.isVisible = gridEnabled
        setIconState(binding.btnGrid, active = gridEnabled)
        binding.btnGrid.contentDescription = getString(
            if (gridEnabled) R.string.grid_on else R.string.grid_off
        )
    }

    // ---------------------------------------------------------------- 更多面板

    private var morePanelOpen = false

    private fun toggleMorePanel() {
        morePanelOpen = !morePanelOpen
        binding.morePanel.isVisible = morePanelOpen
        binding.morePanelDivider.isVisible = morePanelOpen
        setIconState(binding.btnMore, active = morePanelOpen)
    }

    private fun closeMorePanel() {
        if (!morePanelOpen) return
        morePanelOpen = false
        binding.morePanel.isVisible = false
        binding.morePanelDivider.isVisible = false
        setIconState(binding.btnMore, active = false)
    }

    // ---------------------------------------------------------------- 模式与界面

    private fun setMode(newMode: Mode) {
        if (mode == newMode) {
            updateModeUi()
            return
        }
        cancelCountdown()
        mode = newMode
        updateModeUi()
        if (cameraProvider != null) bindUseCases()
    }

    private fun updateModeUi() {
        binding.scanOverlay.isVisible = mode == Mode.SCAN
        // 扫码模式隐藏快门；文档模式快门改为红色（点击启动文档扫描）
        binding.shutterRing.isVisible = mode != Mode.SCAN
        binding.btnCapture.isVisible = mode != Mode.SCAN
        binding.btnCapture.isEnabled = mode != Mode.SCAN && !photoProcessing
        binding.btnCapture.background = if (mode == Mode.DOC) {
            ContextCompat.getDrawable(this, R.drawable.bg_shutter_doc)
        } else {
            ContextCompat.getDrawable(this, R.drawable.bg_shutter_core)
        }
        // 右下角文字提示当前模式对应的快门动作
        binding.modeText.text = when (mode) {
            Mode.SCAN -> getString(R.string.mode_scan)
            Mode.DOC -> getString(R.string.scan_document)
            Mode.PHOTO -> getString(R.string.capture)
        }
        // 扫码模式下闪光灯/滤镜/水印不可用
        val photoMode = mode == Mode.PHOTO
        binding.btnFlash.isVisible = mode != Mode.SCAN
        updateFlashState()
        setIconState(binding.btnFilter, active = currentFilter != Filter.NONE, enabled = photoMode)
        setIconState(binding.btnWatermark, active = watermarkEnabled, enabled = photoMode)
        binding.modePhoto.isSelected = mode == Mode.PHOTO
        binding.modeScan.isSelected = mode == Mode.SCAN
        binding.modeDoc.isSelected = mode == Mode.DOC
        updateTimerUi()
    }

    private fun updateWatermarkUi() {
        setIconState(
            binding.btnWatermark,
            active = watermarkEnabled,
            enabled = mode == Mode.PHOTO
        )
        binding.btnWatermark.contentDescription = getString(
            if (watermarkEnabled) R.string.watermark_on else R.string.watermark_off
        )
        setIconState(
            binding.btnFilter,
            active = currentFilter != Filter.NONE,
            enabled = mode == Mode.PHOTO
        )
        binding.btnFilter.contentDescription = when {
            currentFilter == Filter.NONE -> getString(R.string.filter_default)
            filterStrength < 100 -> getString(
                R.string.filter_label_strength,
                currentFilter.label,
                filterStrength
            )
            else -> getString(R.string.filter_label, currentFilter.label)
        }
    }

    private fun updateTimerUi() {
        binding.btnTimer.contentDescription = if (timerSeconds > 0) {
            getString(R.string.timer_on, timerSeconds)
        } else {
            getString(R.string.timer_off)
        }
        setIconState(
            binding.btnTimer,
            active = timerSeconds > 0,
            enabled = mode == Mode.PHOTO
        )
    }

    private fun updateShareState() {
        val hasPhoto = lastPhotoUri() != null
        setIconState(binding.btnShare, active = false, enabled = hasPhoto)
    }

    // ---------------------------------------------------------------- 定时拍照

    private fun onCaptureClicked() {
        when (mode) {
            Mode.PHOTO -> {
                if (timerSeconds > 0) startCountdown() else capturePhoto()
            }
            Mode.SCAN -> Unit
            Mode.DOC -> launchDocumentScanner()
        }
    }

    private fun showTimerDialog() {
        val labels = TIMER_OPTIONS.map {
            if (it == 0) {
                getString(R.string.timer_disabled)
            } else {
                getString(R.string.timer_seconds_option, it)
            }
        }.toTypedArray()
        val checked = TIMER_OPTIONS.indexOf(timerSeconds).let { if (it >= 0) it else 0 }
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_timer)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                timerSeconds = TIMER_OPTIONS[which]
                updateTimerUi()
                persistSettings()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startCountdown() {
        if (countdownJob?.isActive == true) return
        val seconds = timerSeconds
        if (seconds <= 0) {
            capturePhoto()
            return
        }
        binding.btnCapture.isEnabled = false
        binding.countdownOverlay.isVisible = true
        binding.countdownText.text = seconds.toString()
        countdownJob = lifecycleScope.launch {
            try {
                for (remaining in seconds downTo 1) {
                    binding.countdownText.text = remaining.toString()
                    delay(1000L)
                }
            } finally {
                binding.countdownOverlay.isVisible = false
            }
            if (!isFinishing && !isDestroyed) {
                binding.btnCapture.isEnabled = true
                capturePhoto()
            }
        }
    }

    private fun cancelCountdown() {
        val job = countdownJob
        countdownJob = null
        if (job != null && job.isActive) job.cancel()
        binding.countdownOverlay.isVisible = false
        binding.btnCapture.isEnabled = !photoProcessing
    }

    // ---------------------------------------------------------------- 拍照

    private fun capturePhoto() {
        if (photoProcessing) return
        val capture = imageCapture
        if (capture == null) {
            toast(getString(R.string.capture_failed, "相机未就绪"))
            return
        }
        photoProcessing = true
        binding.btnCapture.isEnabled = false
        // 按下快门时固定滤镜/水印设置，避免拍照完成前修改设置导致结果和预期不一致
        val filter = currentFilter
        val strength = filterStrength
        val wmEnabled = watermarkEnabled
        val wmText = watermarkText
        val file = File(cacheDir, "capture_${System.currentTimeMillis()}.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        try {
            capture.takePicture(
                options,
                ContextCompat.getMainExecutor(this),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        if (filter != Filter.NONE || wmEnabled) toast(R.string.saving)
                        lifecycleScope.launch {
                            try {
                                val uri = withContext(Dispatchers.IO) {
                                    processAndSave(file, filter, wmEnabled, wmText, strength / 100f)
                                }
                                if (uri != null) {
                                    saveLastPhotoUri(uri)
                                    updateThumbnail(uri)
                                    updateShareState()
                                    showSavedSnackbar()
                                } else {
                                    toast(R.string.save_failed)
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
                                photoProcessing = false
                                binding.btnCapture.isEnabled = true
                            }
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        file.delete()
                        photoProcessing = false
                        binding.btnCapture.isEnabled = true
                        toast(
                            getString(
                                R.string.capture_failed,
                                exception.message ?: exception.javaClass.simpleName
                            )
                        )
                    }
                }
            )
        } catch (t: Throwable) {
            file.delete()
            photoProcessing = false
            binding.btnCapture.isEnabled = true
            toast(getString(R.string.capture_failed, t.message ?: t.javaClass.simpleName))
        }
    }

    private fun processAndSave(
        file: File,
        filter: Filter,
        wmEnabled: Boolean,
        wmText: String,
        strength: Float
    ): Uri? {
        val decoded = ImageProcessor.decodeWithRotation(file.absolutePath) ?: return null
        var result = ImageProcessor.applyFilter(this, decoded, filter, strength)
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

    private fun showSavedSnackbar() {
        Snackbar.make(binding.root, R.string.saved_to_gallery, Snackbar.LENGTH_LONG)
            .setAction(R.string.share) { shareLastPhoto() }
            .setAnchorView(binding.bottomBar)
            .show()
    }

    private fun showCameraInfoDialog() {
        val lines = mutableListOf<String>()

        lines.add(
            getString(
                if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                    R.string.camera_info_lense_back
                } else {
                    R.string.camera_info_lense_front
                }
            )
        )

        val capture = imageCapture
        if (capture == null || camera == null) {
            lines.add(getString(R.string.camera_info_unavailable))
        } else {
            // 当前拍照输出分辨率
            val size = capture.resolutionInfo?.resolution
            lines.add(
                getString(
                    R.string.camera_info_resolution,
                    if (size != null) "${size.width}×${size.height}" else "—"
                )
            )

            // 变焦倍率：zoomRatio 已是实际倍率（如 1.0、2.5）
            val zoomRatio = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
            lines.add(getString(R.string.camera_info_zoom, String.format(Locale.US, "%.1fx", zoomRatio)))
        }

        // 闪光灯
        val flashText = when {
            !hasFlash -> getString(R.string.camera_info_flash_unavail)
            flashOn -> getString(R.string.flash_on)
            else -> getString(R.string.flash_off)
        }
        lines.add(getString(R.string.camera_info_flash, flashText))

        // 滤镜
        val filterText = when {
            currentFilter == Filter.NONE -> getString(R.string.filter_default)
            filterStrength < 100 -> getString(
                R.string.filter_label_strength, currentFilter.label, filterStrength
            )
            else -> getString(R.string.filter_label, currentFilter.label)
        }
        lines.add(filterText)

        // 当前模式
        val modeText = when (mode) {
            Mode.PHOTO -> getString(R.string.mode_photo)
            Mode.SCAN -> getString(R.string.mode_scan)
            Mode.DOC -> getString(R.string.mode_doc)
        }
        lines.add(getString(R.string.camera_info_mode, modeText))

        AlertDialog.Builder(this)
            .setTitle(R.string.camera_info_title)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun showFilterDialog() {
        val filters = Filter.values()
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val radioGroup = RadioGroup(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val buttons = ArrayList<RadioButton>(filters.size)
        filters.forEach { filter ->
            val button = AppCompatRadioButton(this).apply {
                id = View.generateViewId()
                text = filter.label
                isChecked = filter == currentFilter
            }
            buttons.add(button)
            radioGroup.addView(button)
        }

        val strengthLabel = TextView(this).apply {
            text = getString(R.string.filter_strength, filterStrength)
        }
        val seekBar = SeekBar(this).apply {
            max = 100
            progress = filterStrength
            isEnabled = currentFilter != Filter.NONE
        }
        val hint = TextView(this).apply {
            text = getString(R.string.filter_strength_hint)
            textSize = 12f
        }
        container.addView(radioGroup)
        container.addView(strengthLabel)
        container.addView(
            seekBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        container.addView(hint)
        // 滤镜较多，放在 ScrollView 里，小屏手机上滑杆也能完整显示
        val scroll = ScrollView(this).apply {
            addView(container)
        }

        var selected = currentFilter
        var workingStrength = filterStrength
        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            val index = buttons.indexOfFirst { it.id == checkedId }
            if (index >= 0) {
                selected = filters[index]
                seekBar.isEnabled = selected != Filter.NONE
            }
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                workingStrength = progress
                strengthLabel.text = getString(R.string.filter_strength, progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        AlertDialog.Builder(this)
            .setTitle(R.string.choose_filter)
            .setView(scroll)
            .setPositiveButton(R.string.ok) { _, _ ->
                currentFilter = selected
                filterStrength = workingStrength
                updateWatermarkUi()
                persistSettings()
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
                persistSettings()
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
        ScanHistory.add(this, value)
        showBarcodeResultDialog(value, resumeAfterDismiss = true)
    }

    private fun showBarcodeResultDialog(value: String, resumeAfterDismiss: Boolean) {
        if (isFinishing || isDestroyed) {
            if (resumeAfterDismiss) resumeScanning()
            return
        }
        val isUrl = value.startsWith("http://") || value.startsWith("https://")
        // 弹窗期间暂停当前分析器；相册识码时即使中途重建过分析器也能正确停住
        if (resumeAfterDismiss) analyzer?.paused = true

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.scan_result_title)
            .setMessage(value)
            .setPositiveButton(R.string.copy) { _, _ ->
                copyToClipboard(value)
                if (resumeAfterDismiss) resumeScanning()
            }
            .setOnCancelListener {
                if (resumeAfterDismiss) resumeScanning()
            }
        if (isUrl) {
            builder.setNegativeButton(R.string.open_link) { _, _ ->
                openUri(Uri.parse(value))
                if (resumeAfterDismiss) resumeScanning()
            }
        } else {
            builder.setNegativeButton(R.string.close) { _, _ ->
                if (resumeAfterDismiss) resumeScanning()
            }
        }
        if (resumeAfterDismiss) {
            builder.setNeutralButton(R.string.continue_scan) { _, _ -> resumeScanning() }
        }
        builder.show()
    }

    private fun resumeScanning() {
        analyzer?.resume()
    }

    private fun resumeScanIfNeeded() {
        if (mode == Mode.SCAN) analyzer?.resume()
    }

    private fun pickImageForScan() {
        // 相册解码/识别期间先暂停相机扫码，避免同时弹出两个结果
        if (mode == Mode.SCAN) analyzer?.paused = true
        try {
            pickImageLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        } catch (t: Throwable) {
            resumeScanIfNeeded()
            toast(getString(R.string.image_scan_failed, t.message ?: t.javaClass.simpleName))
        }
    }

    private fun onGalleryImagePicked(uri: Uri?) {
        if (uri == null) {
            resumeScanIfNeeded()
            return
        }
        scanBarcodeFromGallery(uri)
    }

    private fun scanBarcodeFromGallery(uri: Uri) {
        toast(R.string.recognizing_image)
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                try {
                    ImageProcessor.decodeBitmapFromUri(this@MainActivity, uri, 2048)
                } catch (t: Throwable) {
                    null
                }
            }
            if (bitmap == null) {
                toast(R.string.image_read_failed)
                resumeScanIfNeeded()
                return@launch
            }
            scanBarcodeInBitmap(bitmap)
        }
    }

    private fun scanBarcodeInBitmap(bitmap: Bitmap) {
        val scanner = BarcodeScanning.getClient(BarcodeAnalyzer.scannerOptions())
        try {
            scanner.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { barcodes ->
                    if (isFinishing || isDestroyed) return@addOnSuccessListener
                    val barcode = barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }
                    val value = barcode?.rawValue
                    if (value != null) {
                        ScanHistory.add(this, value)
                        showBarcodeResultDialog(value, resumeAfterDismiss = mode == Mode.SCAN)
                    } else {
                        toast(R.string.no_barcode_found)
                        resumeScanIfNeeded()
                    }
                }
                .addOnFailureListener { error ->
                    if (!isFinishing && !isDestroyed) {
                        toast(
                            getString(
                                R.string.image_scan_failed,
                                error.message ?: error.javaClass.simpleName
                            )
                        )
                    }
                    resumeScanIfNeeded()
                }
                .addOnCompleteListener {
                    scanner.close()
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
        } catch (t: Throwable) {
            scanner.close()
            if (!bitmap.isRecycled) bitmap.recycle()
            resumeScanIfNeeded()
            toast(getString(R.string.image_scan_failed, t.message ?: t.javaClass.simpleName))
        }
    }

    private fun showScanHistoryDialog() {
        val entries = ScanHistory.load(this)
        if (entries.isEmpty()) {
            toast(R.string.scan_history_empty)
            return
        }
        // 在扫码模式下打开历史时先暂停相机识别，关闭历史后再恢复
        val pauseScan = mode == Mode.SCAN
        if (pauseScan) analyzer?.paused = true

        val labels = entries.map { entry ->
            val time = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                .format(Date(entry.time))
            val preview = entry.value.replace('\n', ' ').replace('\r', ' ')
            getString(R.string.scan_history_item, time, preview)
        }.toTypedArray()

        val builder = AlertDialog.Builder(this)
            .setTitle(getString(R.string.scan_history_title, entries.size))
            .setItems(labels) { _, which ->
                showBarcodeResultDialog(
                    entries[which].value,
                    resumeAfterDismiss = pauseScan
                )
            }
            .setNeutralButton(R.string.clear_history) { _, _ ->
                confirmClearScanHistory(pauseScan)
            }
            .setNegativeButton(R.string.close) { _, _ ->
                if (pauseScan) resumeScanning()
            }
        if (pauseScan) {
            builder.setOnCancelListener { resumeScanning() }
        }
        builder.show()
    }

    private fun confirmClearScanHistory(resumeScan: Boolean) {
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.clear_history)
            .setMessage(R.string.clear_history_confirm)
            .setPositiveButton(R.string.ok) { _, _ ->
                ScanHistory.clear(this)
                toast(R.string.scan_history_cleared)
                if (resumeScan) resumeScanning()
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                if (resumeScan) resumeScanning()
            }
        if (resumeScan) {
            builder.setOnCancelListener { resumeScanning() }
        }
        builder.show()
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

    // ---------------------------------------------------------------- 分享

    private fun shareLastPhoto() {
        val uri = lastPhotoUri()
        if (uri == null) {
            toast(R.string.no_photo_to_share)
            return
        }
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newUri(contentResolver, "photo", uri)
            }
            startActivity(Intent.createChooser(send, getString(R.string.share_photo)))
        } catch (t: Throwable) {
            toast(R.string.share_failed)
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
                        toast(
                            getString(
                                R.string.document_start_failed,
                                t.message ?: t.javaClass.simpleName
                            )
                        )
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
            toast(
                getString(
                    R.string.document_start_failed,
                    t.message ?: t.javaClass.simpleName
                )
            )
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

    // ---------------------------------------------------------------- 缩略图与设置

    private fun loadSettings() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val savedFilter = prefs.getString(KEY_FILTER, null)
        if (savedFilter != null) {
            currentFilter = try {
                Filter.valueOf(savedFilter)
            } catch (t: Throwable) {
                Filter.NONE
            }
        }
        filterStrength = prefs.getInt(KEY_FILTER_STRENGTH, 100).coerceIn(0, 100)
        watermarkEnabled = prefs.getBoolean(KEY_WATERMARK_ENABLED, false)
        watermarkText = prefs.getString(KEY_WATERMARK_TEXT, "") ?: ""
        gridEnabled = prefs.getBoolean(KEY_GRID, false)
        val savedTimer = prefs.getInt(KEY_TIMER, 0)
        timerSeconds = if (TIMER_OPTIONS.contains(savedTimer)) savedTimer else 0
    }

    private fun persistSettings() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_FILTER, currentFilter.name)
            .putInt(KEY_FILTER_STRENGTH, filterStrength)
            .putBoolean(KEY_WATERMARK_ENABLED, watermarkEnabled)
            .putString(KEY_WATERMARK_TEXT, watermarkText)
            .putBoolean(KEY_GRID, gridEnabled)
            .putInt(KEY_TIMER, timerSeconds)
            .apply()
    }

    private fun saveLastPhotoUri(uri: Uri) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_LAST_PHOTO, uri.toString())
            .apply()
    }

    private fun lastPhotoUri(): Uri? =
        getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_LAST_PHOTO, null)
            ?.takeIf { it.isNotBlank() }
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

    private fun loadThumbnailBitmap(uri: Uri): Bitmap? = try {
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
        private const val KEY_FILTER = "filter_name"
        private const val KEY_FILTER_STRENGTH = "filter_strength"
        private const val KEY_WATERMARK_ENABLED = "watermark_enabled"
        private const val KEY_WATERMARK_TEXT = "watermark_text"
        private const val KEY_GRID = "grid_enabled"
        private const val KEY_TIMER = "timer_seconds"
        private val TIMER_OPTIONS = intArrayOf(0, 3, 5, 10)
    }
}
