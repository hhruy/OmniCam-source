package com.example.omnicam

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.provider.MediaStore
import android.graphics.Bitmap
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private enum class Mode { PHOTO, VIDEO, SCAN, DOC }

    private lateinit var binding: ActivityMainBinding
    private lateinit var analysisExecutor: ExecutorService

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var analyzer: BarcodeAnalyzer? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var recordTimerJob: Job? = null
    private var recordStartedAt = 0L
    private var recordStartPending = false

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var mode = Mode.PHOTO
    private var flashOn = false
    private var hasFlash = false
    private var currentFilter = Filter.NONE
    private var filterStrength = 100
    /** 叠在取景器图层上的画笔，colorFilter 为实时滤镜预览。 */
    private val previewPaint = Paint()
    private var watermarkEnabled = false
    private var watermarkText = ""
    private var watermarkPosition = 0
    private var watermarkSize = 100
    private var watermarkAlpha = 100
    private var gridEnabled = false
    private var gridStyle = GridLevelOverlay.STYLE_THIRDS
    private var timerSeconds = 0
    private var aspectRatio = "4:3"
    private var appliedAspect = ""
    private var exposureIndex = 0
    private var hiddenFilters: MutableSet<Filter> = HashSet()
    private var proEnabled = false
    private var proIso = 400
    private var proExposureNs = 10_000_000L
    private var proFocusDistance = 0f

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

    /** 录音权限：同意后开始带声音录制，拒绝也继续录无声视频。 */
    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (recordStartPending) {
                recordStartPending = false
                startRecording(recordWithAudio = granted)
            }
        }

    // ---------------------------------------------------------------- 生命周期

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        analysisExecutor = Executors.newSingleThreadExecutor()
        loadSettings()
        setupUi()
        if (hasCameraPermission()) {
            startCamera()
        } else {
            showPermissionLayout()
        }
        loadThumbnail()
    }

    /**
     * 创建/重建整套界面：inflate 当前方向的布局、绑定事件、生成底部控件。
     * 首次启动和旋转时都会调用；旋转时相机不重新绑定，所以不会闪退。
     */
    private fun setupUi() {
        closeMorePanelImmediate()
        filterBarOpen = false
        quickPanelKind = null
        quickWatermarkEdit = null
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 实时滤镜预览通过给预览图层设置 ColorMatrix 颜色滤镜实现，TextureView（COMPATIBLE）才支持
        binding.previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE

        binding.btnGrantPermission.setOnClickListener {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
        binding.modePhoto.setOnClickListener { setMode(Mode.PHOTO) }
        binding.modeVideo.setOnClickListener { setMode(Mode.VIDEO) }
        binding.modeScan.setOnClickListener { setMode(Mode.SCAN) }
        binding.modeDoc.setOnClickListener { setMode(Mode.DOC) }
        binding.btnCapture.setOnClickListener { onCaptureClicked() }
        // 拍照模式下长按快门连拍
        binding.btnCapture.setOnLongClickListener {
            if (mode == Mode.PHOTO && !photoProcessing) {
                captureBurst()
                true
            } else {
                false
            }
        }
        binding.btnStatusInfo.setOnClickListener { showCameraInfoDialog() }
        binding.countdownOverlay.setOnClickListener { cancelCountdown() }
        binding.thumbnail.setOnClickListener {
            lastPhotoUri()?.let { openUri(it) }
        }
        setupControlStrip()
        setupFilterPanel()
        rebuildControls()
        // 底栏高度确定后，把更多面板锚在它上方；取景画面避开底栏（滤镜面板展开时自动缩小）
        binding.bottomBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (morePanelOpen) layoutMorePanelAboveBottomBar()
            if (quickPanelKind != null) layoutQuickPanelAboveControls()
            fitPreviewAboveControls()
        }
        binding.stripBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            fitPreviewAboveControls()
        }
        fitPreviewAboveControls()
        setupPreviewGestures()

        updateModeUi()
        updateWatermarkUi()
        updateGridUi()
        updateShareState()
        updateStatusBadge()
        // 相机已就绪时，预览要重新挂到新的 PreviewView 上
        if (cameraProvider != null) rebindPreviewOnly()
        // 之前已经拿到最近照片的话，缩略图也要补回来
        lastPhotoUri()?.let { updateThumbnail(it) }
    }

    /** 旋转时不重建 Activity，只重建界面；相机用例保持绑定，仅把预览指向新的 PreviewView。 */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        setupUi()
    }

    /** 取景画面收在底部控制栏上方，避免被底部选项挡住（竖屏是底栏，横屏是底部参数条）；高度变化时自动跟随。 */
    private fun fitPreviewAboveControls() {
        if (!::binding.isInitialized) return
        val landscape = resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val lp = binding.previewView.layoutParams as? android.widget.FrameLayout.LayoutParams ?: return
        val bottom = if (landscape) binding.stripBar.height else binding.bottomBar.height
        if (lp.bottomMargin != bottom) {
            lp.bottomMargin = bottom
            binding.previewView.layoutParams = lp
        }
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun openPhotoEditor() {
        val uri = lastPhotoUri()
        if (uri == null) {
            toast(R.string.no_photo_to_share)
            return
        }
        startActivity(
            Intent(this, EditActivity::class.java).putExtra(EditActivity.EXTRA_URI, uri.toString())
        )
    }

    /** 设置界面里可能改了滤镜、水印、定时、九宫格或底部布局，回到取景页时按本地设置重新同步界面。 */
    private fun applySavedSettings() {
        loadSettings()
        if (!::binding.isInitialized) return
        rebuildControls()
        updateGridUi()
        updateWatermarkUi()
        updateTimerUi()
        if (filterBarOpen) rebuildFilterRow()
        applyPreviewFilter()
        // 画幅比例改变需要重新绑定 ImageCapture 才会生效
        if (cameraProvider != null && hasCameraPermission() && aspectRatio != appliedAspect) bindUseCases()
        applyProMode()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        applySavedSettings()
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
        // 倒计时中按返回先取消倒计时；滤镜条/更多面板打开时先收起；否则才退出
        if (countdownJob?.isActive == true) {
            cancelCountdown()
            return
        }
        if (filterBarOpen) {
            closeFilterBar()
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
        // 顺序很重要：先把用例从相机解绑（分析器不再收到新帧），再关分析器和线程池，
        // 否则分析器可能在线程池关闭后还在处理帧，导致旋转重建时闪退。
        camera?.cameraInfo?.zoomState?.removeObservers(this)
        imageAnalysis?.clearAnalyzer()
        cameraProvider?.unbindAll()
        camera = null
        imageAnalysis = null
        analyzer?.close()
        analyzer = null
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
        stopRecordingIfActive()
        imageAnalysis?.clearAnalyzer()
        analyzer?.close()
        analyzer = null
        imageAnalysis = null
        videoCapture = null
        imageCapture = null

        val preview = Preview.Builder().build()
        preview.setSurfaceProvider(binding.previewView.surfaceProvider)
        val useCases = mutableListOf<UseCase>(preview)

        if (mode == Mode.VIDEO) {
            val recorder = Recorder.Builder()
                .setQualitySelector(
                    QualitySelector.from(
                        Quality.FHD,
                        FallbackStrategy.higherQualityOrLowerThan(Quality.SD)
                    )
                )
                .build()
            val video = VideoCapture.withOutput(recorder)
            video.targetRotation = binding.previewView.display?.rotation ?: Surface.ROTATION_0
            videoCapture = video
            useCases.add(video)
        } else {
            val builder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            when (aspectRatio) {
                "16:9" -> builder.setTargetAspectRatio(AspectRatio.RATIO_16_9)
                else -> builder.setTargetAspectRatio(AspectRatio.RATIO_4_3)
            }
            val capture = builder.build()
            capture.targetRotation = binding.previewView.display?.rotation ?: Surface.ROTATION_0
            imageCapture = capture
            useCases.add(capture)
            appliedAspect = aspectRatio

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
        }

        try {
            // 解绑前先移除旧相机的缩放监听，避免重复绑定后回调叠加
            camera?.cameraInfo?.zoomState?.removeObservers(this)
            camera = provider.bindToLifecycle(this, selector, *useCases.toTypedArray())
            hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
            exposureIndex = 0
            updateFlashState()
            updateStatusBadge()
            updateExposureStrip()
            // 缩放变化时同步顶部状态牌的倍率显示
            camera?.cameraInfo?.zoomState?.observe(this) { updateStatusBadge(it.zoomRatio) }
            applyProMode()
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

    // ---------------------------------------------------------------- 曝光补偿与专业模式

    /** 曝光补偿档位（按 0.5EV 一档，value 是 CameraX 的 compensation index）。 */
    private fun exposureSteps(): List<ControlStrip.Step> {
        val state = camera?.cameraInfo?.exposureState
        if (state == null || !state.isExposureCompensationSupported) {
            return listOf(ControlStrip.Step(0, "+0.0"))
        }
        val range = state.exposureCompensationRange
        val step = state.exposureCompensationStep.toFloat().let { if (it <= 0f) 1f else it }
        val perHalf = kotlin.math.round(0.5f / step).toInt().coerceAtLeast(1)
        val steps = ArrayList<ControlStrip.Step>()
        var i = range.lower
        while (i <= range.upper) {
            steps.add(ControlStrip.Step(i, String.format(Locale.US, "%+.1f", i * step)))
            i += perHalf
        }
        if (steps.isEmpty()) steps.add(ControlStrip.Step(0, "+0.0"))
        return steps
    }

    private fun updateExposureStrip() {
        if (!::binding.isInitialized) return
        binding.controlStrip.updateItem(stripItemFor(ControlKind.EXPOSURE))
    }

    /** 曝光补偿归零（再点一次曝光格或曝光图标）。 */
    private fun resetExposure() {
        exposureIndex = 0
        try {
            camera?.cameraControl?.setExposureCompensationIndex(0)
        } catch (_: Throwable) {
        }
        updateExposureStrip()
        refreshControlStates()
    }

    /** 专业模式：Camera2 互操作，AE/AF 关闭后手动设置 ISO、曝光时间（ns）和对焦距离（屈光度）。 */
    private fun applyProMode() {
        val cam = camera ?: return
        try {
            val control = Camera2CameraControl.from(cam.cameraControl)
            if (proEnabled && mode != Mode.SCAN && mode != Mode.DOC) {
                val options = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(
                        CaptureRequest.CONTROL_AE_MODE,
                        CameraMetadata.CONTROL_AE_MODE_OFF
                    )
                    .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, proIso)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, proExposureNs)
                    .setCaptureRequestOption(
                        CaptureRequest.CONTROL_AF_MODE,
                        CameraMetadata.CONTROL_AF_MODE_OFF
                    )
                    .setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, proFocusDistance)
                    .build()
                control.setCaptureRequestOptions(options)
            } else {
                control.clearCaptureRequestOptions()
            }
        } catch (_: Throwable) {
            // 个别机型不支持 Camera2 互操作，忽略即可
        }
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
        val capture = imageCapture ?: return
        capture.flashMode = if (flashOn && hasFlash) {
            ImageCapture.FLASH_MODE_ON
        } else {
            ImageCapture.FLASH_MODE_OFF
        }
        refreshControlStates()
        if (::binding.isInitialized) binding.controlStrip.updateItem(stripItemFor(ControlKind.FLASH))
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
        binding.gridOverlay.style = gridStyle
        binding.gridOverlay.isVisible = gridEnabled
        refreshControlStates()
        if (::binding.isInitialized) binding.controlStrip.updateItem(stripItemFor(ControlKind.GRID))
    }

    // ---------------------------------------------------------------- 底部控件：参数条 / 常用栏 / 更多面板

    /** 当前布局（常用 + 更多），从设置加载。 */
    private var controlLayout: ControlLayout = ControlLayout.DEFAULT

    /** 每个 kind 当前对应的图标按钮（常用栏和更多面板里各最多一个，用列表存）。 */
    private val controlViews = HashMap<ControlKind, MutableList<android.widget.ImageView>>()

    /** 参数条里当前显示的项目 id（就是 kind.name）。默认选中滤镜。 */
    private var stripSelectedId: String? = ControlKind.FILTER.name

    // ---- 构建

    private fun setupControlStrip() {
        binding.controlStrip.onSelected = { item ->
            stripSelectedId = item.id
            // 参数条切换到别的功能时，自动收起滤镜面板和快捷面板
            if (item.id != ControlKind.FILTER.name && filterBarOpen) closeFilterBar()
            val quick = quickPanelKind
            if (quick != null && item.id != quick.name) closeQuickPanel()
        }
        // 选中项上纵向滑动：非滤镜换档位（滤镜则调强度）
        binding.controlStrip.onStep = { item, newIndex -> applyStripStep(item, newIndex) }
        // 只有滤镜有“强度”维度，纵向滑调强度
        binding.controlStrip.hasStrength = { item -> item.id == ControlKind.FILTER.name }
        binding.controlStrip.onStrengthDelta = { item, delta ->
            if (item.id == ControlKind.FILTER.name && currentFilter != Filter.NONE) {
                filterStrength = (filterStrength + delta).coerceIn(0, 100)
                persistSettings()
                updateWatermarkUi()
            }
        }
        binding.controlStrip.onTap = { item ->
            ControlKind.fromName(item.id)?.let { kind ->
                when (kind) {
                    ControlKind.FLASH -> toggleFlash()
                    ControlKind.GRID -> toggleGrid()
                    // 点滤镜格：展开/收起一排滤镜按钮
                    ControlKind.FILTER -> toggleFilterBar()
                    ControlKind.WATERMARK -> toggleQuickPanel(ControlKind.WATERMARK)
                    ControlKind.TIMER -> toggleQuickPanel(ControlKind.TIMER)
                    ControlKind.EXPOSURE -> resetExposure()
                    else -> Unit
                }
            }
        }
    }

    /** 记住用户上次选的非原图滤镜，点滤镜格时可快速切回去。 */
    private var lastNonNoneFilter: Filter = Filter.VINTAGE

    /** 根据布局重建常用栏图标、更多面板图标和参数条。 */
    private fun rebuildControls() {
        controlViews.clear()

        // 常用栏：横向滚动的一排图标
        binding.functionRow.removeAllViews()
        for (kind in controlLayout.primary) {
            binding.functionRow.addView(makeControlButton(kind, inMorePanel = false))
        }
        // 「更多」按钮固定放在常用栏末尾
        binding.functionRow.addView(makeMoreButton())

        // 更多面板：4 列网格
        binding.morePanelGrid.removeAllViews()
        for (kind in controlLayout.more) {
            binding.morePanelGrid.addView(makeControlButton(kind, inMorePanel = true))
        }

        rebuildStrip()
        refreshControlStates()
    }

    /** 参数条只放“可调值”的项目，按用户在常用栏里的顺序，再接上更多里的。 */
    private fun rebuildStrip() {
        val ordered = controlLayout.primary + controlLayout.more
        val items = ordered.filter { !it.isAction }.map { stripItemFor(it) }
        binding.controlStrip.setItems(items, selectId = stripSelectedId?.takeIf { id -> items.any { it.id == id } })
    }

    /** 生成某个 kind 在参数条里的显示（标题 + 当前值 + 可选档位）。 */
    private fun stripItemFor(kind: ControlKind): ControlStrip.Item {
        val ctx = this
        return when (kind) {
            ControlKind.FLASH -> {
                val steps = listOf(
                    ControlStrip.Step(0, getString(R.string.value_off)),
                    ControlStrip.Step(1, getString(R.string.value_on))
                )
                val idx = if (flashOn && hasFlash) 1 else 0
                ControlStrip.Item(kind.name, getString(R.string.flash_off), steps[idx].label, steps, idx)
            }
            ControlKind.GRID -> {
                val steps = listOf(
                    ControlStrip.Step(0, getString(R.string.value_off)),
                    ControlStrip.Step(1, getString(R.string.value_on))
                )
                val idx = if (gridEnabled) 1 else 0
                ControlStrip.Item(kind.name, getString(R.string.grid_off), steps[idx].label, steps, idx)
            }
            ControlKind.FILTER -> {
                val filters = Filter.values()
                val steps = filters.map { f -> ControlStrip.Step(f.ordinal, f.label) }
                val idx = currentFilter.ordinal.coerceIn(0, steps.lastIndex)
                val value = if (currentFilter == Filter.NONE) {
                    getString(R.string.value_original)
                } else if (filterStrength < 100) {
                    getString(R.string.value_filter_strength, currentFilter.shortLabel, filterStrength)
                } else {
                    currentFilter.shortLabel
                }
                ControlStrip.Item(kind.name, getString(R.string.choose_filter), value, steps, idx)
            }
            ControlKind.WATERMARK -> {
                val steps = listOf(
                    ControlStrip.Step(0, getString(R.string.value_off)),
                    ControlStrip.Step(1, getString(R.string.value_on))
                )
                val idx = if (watermarkEnabled) 1 else 0
                ControlStrip.Item(kind.name, getString(R.string.watermark_title), steps[idx].label, steps, idx)
            }
            ControlKind.TIMER -> {
                val steps = TIMER_OPTIONS.map { s ->
                    ControlStrip.Step(s, if (s == 0) getString(R.string.value_off) else getString(R.string.value_seconds, s))
                }
                val idx = TIMER_OPTIONS.indexOf(timerSeconds).let { if (it >= 0) it else 0 }
                ControlStrip.Item(kind.name, getString(R.string.timer_off), steps[idx].label, steps, idx)
            }
            ControlKind.EXPOSURE -> {
                val steps = exposureSteps()
                val idx = steps.indexOfFirst { it.value == exposureIndex }.let { if (it >= 0) it else 0 }
                ControlStrip.Item(kind.name, getString(R.string.exposure_compensation), steps[idx].label, steps, idx)
            }
            else -> ControlStrip.Item(kind.name, getString(kind.labelRes), "", emptyList(), 0)
        }
    }

    /** 用户在参数条上上下滑，把某个项目切到第 newIndex 档。 */
    private fun applyStripStep(item: ControlStrip.Item, newIndex: Int) {
        val kind = ControlKind.fromName(item.id) ?: return
        when (kind) {
            ControlKind.FLASH -> {
                val want = newIndex == 1
                if (want != flashOn) toggleFlash()
            }
            ControlKind.GRID -> {
                val want = newIndex == 1
                if (want != gridEnabled) toggleGrid()
            }
            ControlKind.FILTER -> {
                val f = Filter.values().getOrNull(newIndex) ?: return
                currentFilter = f
                if (f != Filter.NONE) {
                    lastNonNoneFilter = f
                    if (filterStrength == 0) filterStrength = 100
                }
                persistSettings()
                updateWatermarkUi()
            }
            ControlKind.WATERMARK -> {
                watermarkEnabled = newIndex == 1
                persistSettings()
                updateWatermarkUi()
            }
            ControlKind.TIMER -> {
                timerSeconds = TIMER_OPTIONS.getOrNull(newIndex) ?: 0
                persistSettings()
                updateTimerUi()
            }
            ControlKind.EXPOSURE -> {
                val index = item.steps.getOrNull(newIndex)?.value ?: return
                exposureIndex = index
                try {
                    camera?.cameraControl?.setExposureCompensationIndex(index)
                } catch (_: Throwable) {
                }
            }
            else -> Unit
        }
        // 立刻刷新参数条上这一项的显示
        binding.controlStrip.updateItem(stripItemFor(kind))
    }

    // ---- 滤镜面板：全部滤镜 + 强度滑杆

    private var filterBarOpen = false

    /** 滤镜强度滑杆：拖动时实时更新预览，松手即保存。 */
    private fun setupFilterPanel() {
        binding.filterStrengthSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || currentFilter == Filter.NONE) return
                filterStrength = progress.coerceIn(0, 100)
                persistSettings()
                updateWatermarkUi()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    private fun toggleFilterBar() {
        if (filterBarOpen) closeFilterBar() else openFilterBar()
    }

    private fun openFilterBar() {
        filterBarOpen = true
        rebuildFilterRow()
        binding.filterBar.isVisible = true
        binding.filterBar.alpha = 0f
        binding.filterBar.animate().alpha(1f).setDuration(150L).start()
        refreshControlStates()
    }

    private fun closeFilterBar() {
        if (!filterBarOpen) return
        filterBarOpen = false
        binding.filterBar.animate().alpha(0f).setDuration(130L)
            .withEndAction { if (!filterBarOpen) binding.filterBar.isVisible = false }
            .start()
        refreshControlStates()
    }

    // ---- 快捷设置面板（水印 / 定时）：从底部往上展开，带动画

    private var quickPanelKind: ControlKind? = null
    private var quickWatermarkEdit: EditText? = null

    private fun layoutQuickPanelAboveControls() {
        val lp = binding.quickPanel.layoutParams as? android.widget.FrameLayout.LayoutParams ?: return
        val landscape = resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (landscape) {
            lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            lp.leftMargin = binding.bottomBar.width
            lp.rightMargin = binding.rightBar?.width ?: 0
            lp.bottomMargin = binding.stripBar.height
        } else {
            lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            lp.leftMargin = 0
            lp.rightMargin = 0
            lp.bottomMargin = binding.bottomBar.height
        }
        binding.quickPanel.layoutParams = lp
    }

    private fun toggleQuickPanel(kind: ControlKind) {
        if (quickPanelKind == kind) closeQuickPanel() else openQuickPanel(kind)
    }

    private fun openQuickPanel(kind: ControlKind) {
        if (filterBarOpen) closeFilterBar()
        if (morePanelOpen) closeMorePanel()
        quickPanelKind = kind
        binding.quickPanelTitle.text = getString(kind.labelRes)
        rebuildQuickPanel()
        layoutQuickPanelAboveControls()
        binding.quickPanel.alpha = 0f
        binding.quickPanel.translationY = 24.dp.toFloat()
        binding.quickPanel.isVisible = true
        binding.quickPanel.animate().alpha(1f).translationY(0f).setDuration(180L).start()
    }

    private fun closeQuickPanel() {
        if (quickPanelKind == null) return
        // 收起前保存正在编辑的水印文字
        quickWatermarkEdit?.let { edit ->
            val text = edit.text.toString().trim()
            if (text != watermarkText) {
                watermarkText = text
                persistSettings()
            }
        }
        quickWatermarkEdit = null
        quickPanelKind = null
        binding.quickPanel.animate().alpha(0f).translationY(24.dp.toFloat()).setDuration(150L)
            .withEndAction { if (quickPanelKind == null) binding.quickPanel.isVisible = false }
            .start()
    }

    private fun rebuildQuickPanel() {
        val kind = quickPanelKind ?: return
        quickWatermarkEdit = null
        binding.quickPanelContent.removeAllViews()
        when (kind) {
            ControlKind.TIMER -> buildTimerPanel()
            ControlKind.WATERMARK -> buildWatermarkPanel()
            else -> Unit
        }
    }

    private fun optionChip(text: String, selected: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(if (selected) Color.parseColor("#FFE53935") else Color.WHITE)
        alpha = if (selected) 1f else 0.85f
        setPadding(14.dp, 8.dp, 14.dp, 8.dp)
        val out = android.util.TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
        setBackgroundResource(out.resourceId)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = 6.dp }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun buildTimerPanel() {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        TIMER_OPTIONS.forEach { sec ->
            val label = if (sec == 0) getString(R.string.timer_disabled) else getString(R.string.timer_seconds_option, sec)
            row.addView(optionChip(label, selected = timerSeconds == sec) {
                timerSeconds = sec
                persistSettings()
                updateTimerUi()
                rebuildQuickPanel()
            })
        }
        binding.quickPanelContent.addView(row)
    }

    private fun buildWatermarkPanel() {
        val enableSwitch = Switch(this).apply {
            text = getString(R.string.watermark_switch)
            isChecked = watermarkEnabled
            setOnCheckedChangeListener { _, checked ->
                watermarkEnabled = checked
                persistSettings()
                updateWatermarkUi()
            }
        }
        binding.quickPanelContent.addView(enableSwitch)

        val edit = EditText(this).apply {
            hint = getString(R.string.watermark_hint)
            setText(watermarkText)
        }
        quickWatermarkEdit = edit
        binding.quickPanelContent.addView(
            edit,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val posRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val posLabels = arrayOf(
            getString(R.string.wm_pos_bottom_left),
            getString(R.string.wm_pos_bottom_right),
            getString(R.string.wm_pos_top_left),
            getString(R.string.wm_pos_top_right)
        )
        posLabels.forEachIndexed { i, label ->
            posRow.addView(optionChip(label, selected = watermarkPosition == i) {
                watermarkPosition = i
                persistSettings()
                rebuildQuickPanel()
            })
        }
        binding.quickPanelContent.addView(posRow)

        val sizeLabel = TextView(this).apply {
            text = getString(R.string.watermark_size, watermarkSize)
            textSize = 12f
            setTextColor(Color.parseColor("#CCFFFFFF"))
            setPadding(0, 8.dp, 0, 0)
        }
        val sizeSeek = SeekBar(this).apply {
            max = 150
            progress = (watermarkSize - 50).coerceIn(0, 150)
        }
        sizeSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                watermarkSize = progress + 50
                sizeLabel.text = getString(R.string.watermark_size, watermarkSize)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                persistSettings()
            }
        })
        binding.quickPanelContent.addView(sizeLabel)
        binding.quickPanelContent.addView(
            sizeSeek,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val alphaLabel = TextView(this).apply {
            text = getString(R.string.watermark_alpha, watermarkAlpha)
            textSize = 12f
            setTextColor(Color.parseColor("#CCFFFFFF"))
        }
        val alphaSeek = SeekBar(this).apply {
            max = 80
            progress = (watermarkAlpha - 20).coerceIn(0, 80)
        }
        alphaSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                watermarkAlpha = progress + 20
                alphaLabel.text = getString(R.string.watermark_alpha, watermarkAlpha)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                persistSettings()
            }
        })
        binding.quickPanelContent.addView(alphaLabel)
        binding.quickPanelContent.addView(
            alphaSeek,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
    }

    /** 滤镜面板里显示的滤镜（被用户隐藏的不显示；全部隐藏时仍显示全部，免得没法选）。 */
    private fun visibleFilters(): List<Filter> {
        val all = Filter.values().toList()
        val shown = all.filter { it !in hiddenFilters }
        return if (shown.isEmpty()) all else shown
    }

    /** 长按滤镜格：隐藏 / 重新显示该滤镜（设置页里也能统一管理）。 */
    private fun toggleHideFilter(f: Filter) {
        if (f == Filter.NONE) return
        if (hiddenFilters.contains(f)) hiddenFilters.remove(f) else hiddenFilters.add(f)
        if (currentFilter in hiddenFilters) currentFilter = Filter.NONE
        persistSettings()
        rebuildFilterRow()
        updateWatermarkUi()
    }

    /** 把全部（未隐藏的）滤镜铺成 4 列网格（一次全部可见），当前滤镜高亮红色。 */
    private fun rebuildFilterRow() {
        binding.filterGrid.removeAllViews()
        for (f in visibleFilters()) {
            val tv = TextView(this).apply {
                text = f.shortLabel
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                // 名字长的滤镜（Apple Log 2 / 小米·繁华如梦）窄屏上自动缩小字号，保证完整显示
                setAutoSizeTextTypeUniformWithConfiguration(
                    7, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP
                )
                setPadding(1.dp, 0, 1.dp, 0)
                layoutParams = android.widget.GridLayout.LayoutParams().apply {
                    width = 0
                    height = 34.dp
                    columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
                    setMargins(2.dp, 2.dp, 2.dp, 2.dp)
                }
                val out = android.util.TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
                setBackgroundResource(out.resourceId)
                isClickable = true
                isFocusable = true
                isLongClickable = true
            }
            tv.setOnClickListener { selectFilter(f) }
            tv.setOnLongClickListener {
                toggleHideFilter(f)
                true
            }
            binding.filterGrid.addView(tv)
        }
        refreshFilterRowStates()
    }

    private fun refreshFilterRowStates() {
        val accent = Color.parseColor("#FFE53935")
        val filters = visibleFilters()
        for (i in 0 until binding.filterGrid.childCount) {
            val tv = binding.filterGrid.getChildAt(i) as? TextView ?: continue
            val f = filters.getOrNull(i) ?: continue
            val isSel = f == currentFilter
            tv.setTextColor(if (isSel) accent else Color.WHITE)
            tv.alpha = if (isSel) 1f else 0.85f
        }
        refreshFilterStrengthUi()
    }

    private fun refreshFilterStrengthUi() {
        val label = getString(R.string.filter_strength, filterStrength)
        if (binding.filterStrengthLabel.text.toString() != label) {
            binding.filterStrengthLabel.text = label
        }
        val enabled = currentFilter != Filter.NONE
        binding.filterStrengthSeek.isEnabled = enabled
        binding.filterStrengthLabel.alpha = if (enabled) 1f else 0.45f
        binding.filterStrengthSeek.alpha = if (enabled) 1f else 0.45f
        if (binding.filterStrengthSeek.progress != filterStrength) {
            binding.filterStrengthSeek.progress = filterStrength
        }
    }

    private fun selectFilter(f: Filter) {
        currentFilter = f
        if (f != Filter.NONE) {
            lastNonNoneFilter = f
            if (filterStrength == 0) filterStrength = 100
        }
        persistSettings()
        updateWatermarkUi()
    }

    // ---- 创建图标按钮

    private fun makeControlButton(kind: ControlKind, inMorePanel: Boolean): android.widget.ImageView {
        val ctx = this
        val size = if (inMorePanel) 48.dp else 44.dp
        val iv = android.widget.ImageView(ctx).apply {
            layoutParams = if (inMorePanel) {
                android.widget.GridLayout.LayoutParams().apply {
                    width = 0
                    height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
                    setMargins(2.dp, 10.dp, 2.dp, 10.dp)
                }
            } else {
                android.view.ViewGroup.MarginLayoutParams(size, size).apply { marginStart = 0.dp; marginEnd = 0.dp }
            }
            setImageResource(kind.icon)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            val out = android.util.TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, out, true)
            setBackgroundResource(out.resourceId)
            contentDescription = getString(kind.labelRes)
            isClickable = true
            isFocusable = true
        }
        iv.setOnClickListener { onControlClicked(kind) }
        controlViews.getOrPut(kind) { mutableListOf() }.add(iv)
        return iv
    }

    private fun makeMoreButton(): android.widget.ImageView {
        val iv = android.widget.ImageView(this).apply {
            layoutParams = android.view.ViewGroup.MarginLayoutParams(44.dp, 44.dp).apply {
                marginStart = 0.dp
                marginEnd = 0.dp
            }
            setImageResource(R.drawable.ic_more)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            val out = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, out, true)
            setBackgroundResource(out.resourceId)
            contentDescription = getString(R.string.more)
            isClickable = true
            isFocusable = true
        }
        iv.setOnClickListener { toggleMorePanel() }
        moreButton = iv
        return iv
    }

    private var moreButton: android.widget.ImageView? = null

    private fun onControlClicked(kind: ControlKind) {
        // 点了别的功能图标时，先收起滤镜面板和快捷面板
        if (kind != ControlKind.FILTER && filterBarOpen) closeFilterBar()
        val quick = quickPanelKind
        if (quick != null && quick != kind) closeQuickPanel()
        when (kind) {
            ControlKind.FLASH -> toggleFlash()
            ControlKind.FLIP -> switchCamera()
            ControlKind.GRID -> toggleGrid()
            // 滤镜：展开/收起一排滤镜按钮
            ControlKind.FILTER -> toggleFilterBar()
            ControlKind.WATERMARK -> toggleQuickPanel(ControlKind.WATERMARK)
            ControlKind.TIMER -> toggleQuickPanel(ControlKind.TIMER)
            ControlKind.EXPOSURE -> resetExposure()
            ControlKind.EDIT -> { closeMorePanel(); openPhotoEditor() }
            ControlKind.GALLERY_SCAN -> { closeMorePanel(); pickImageForScan() }
            ControlKind.HISTORY -> { closeMorePanel(); showScanHistoryDialog() }
            ControlKind.SHARE -> shareLastPhoto()
            ControlKind.SETTINGS -> { closeMorePanel(); openSettings() }
        }
    }

    // ---- 刷新所有图标的状态（颜色 / 可用性）

    private fun refreshControlStates() {
        val photoMode = mode == Mode.PHOTO
        for (kind in ControlKind.entries) {
            val views = controlViews[kind] ?: continue
            val active = when (kind) {
                ControlKind.FLASH -> flashOn && hasFlash
                ControlKind.GRID -> gridEnabled
                ControlKind.FILTER -> currentFilter != Filter.NONE || filterBarOpen
                ControlKind.EXPOSURE -> exposureIndex != 0
                ControlKind.WATERMARK -> watermarkEnabled
                ControlKind.TIMER -> timerSeconds > 0
                else -> false
            }
            val enabled = when (kind) {
                ControlKind.FLASH -> hasFlash && mode != Mode.SCAN
                ControlKind.FILTER, ControlKind.WATERMARK, ControlKind.TIMER -> photoMode
                ControlKind.EXPOSURE -> mode != Mode.SCAN && mode != Mode.DOC && camera != null
                ControlKind.SHARE, ControlKind.EDIT -> lastPhotoUri() != null
                else -> true
            }
            for (v in views) {
                v.visibility = if (kind == ControlKind.FLASH && mode == Mode.SCAN) android.view.View.GONE else android.view.View.VISIBLE
                setIconState(v, active = active, enabled = enabled)
            }
        }
        moreButton?.let { setIconState(it, active = morePanelOpen) }
    }

    // ---- 更多面板：从底部滑出

    private var morePanelOpen = false

    private fun layoutMorePanelAboveBottomBar() {
        val lp = binding.morePanel.layoutParams as? android.widget.FrameLayout.LayoutParams ?: return
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (landscape) {
            // 横屏：更多面板从左侧滑出，盖在左栏之上，高度占满（底部参数条以上）
            lp.width = binding.bottomBar.width.coerceAtLeast((200 * resources.displayMetrics.density).toInt())
            lp.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            lp.bottomMargin = binding.stripBar.height
            lp.leftMargin = 0
        } else {
            // 竖屏：更多面板位于底栏上方
            lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            lp.height = (200 * resources.displayMetrics.density).toInt()
            lp.bottomMargin = binding.bottomBar.height
            lp.leftMargin = 0
        }
        binding.morePanel.layoutParams = lp
    }

    private fun toggleMorePanel() {
        if (morePanelOpen) closeMorePanel() else openMorePanel()
    }

    private fun openMorePanel() {
        if (morePanelOpen) return
        morePanelOpen = true
        layoutMorePanelAboveBottomBar()
        binding.morePanel.isVisible = true
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        binding.morePanel.alpha = 0f
        if (landscape) {
            binding.morePanel.translationX = -40.dp.toFloat()
            binding.morePanel.translationY = 0f
        } else {
            binding.morePanel.translationX = 0f
            binding.morePanel.translationY = 40.dp.toFloat()
        }
        binding.morePanel.animate()
            .alpha(1f)
            .translationX(0f)
            .translationY(0f)
            .setDuration(180L)
            .start()
        refreshControlStates()
    }

    private fun closeMorePanel() {
        if (!morePanelOpen) return
        morePanelOpen = false
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        binding.morePanel.animate()
            .alpha(0f)
            .translationX(if (landscape) -40.dp.toFloat() else 0f)
            .translationY(if (landscape) 0f else 40.dp.toFloat())
            .setDuration(160L)
            .withEndAction {
                if (!morePanelOpen) binding.morePanel.isVisible = false
                binding.morePanel.translationX = 0f
                binding.morePanel.translationY = 0f
            }
            .start()
        refreshControlStates()
    }

    /** 不带动画地立刻收起更多面板（重建界面前调用，旧 View 即将被丢弃）。 */
    private fun closeMorePanelImmediate() {
        morePanelOpen = false
    }

    /** 界面重建后，把相机预览重新指向新的 PreviewView，不重绑其它用例。 */
    private fun rebindPreviewOnly() {
        val provider = cameraProvider ?: return
        try {
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(binding.previewView.surfaceProvider)
            provider.unbindAll()
            val useCases = mutableListOf<UseCase>(preview)
            imageCapture?.let { useCases.add(it) }
            imageAnalysis?.let { useCases.add(it) }
            videoCapture?.let { useCases.add(it) }
            var selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            if (!provider.hasCamera(selector)) {
                selector = CameraSelector.Builder().requireLensFacing(
                    if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT
                    else CameraSelector.LENS_FACING_BACK
                ).build()
            }
            camera = provider.bindToLifecycle(this, selector, *useCases.toTypedArray())
            camera?.cameraInfo?.zoomState?.observe(this) { updateStatusBadge(it.zoomRatio) }
        } catch (t: Throwable) {
            // 预览重挂失败不影响其它功能，忽略
        }
    }

    private fun persistLayout() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_CONTROL_LAYOUT, controlLayout.serialize())
            .apply()
    }

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- 模式与界面

    private fun setMode(newMode: Mode) {
        if (mode == newMode) {
            updateModeUi()
            return
        }
        cancelCountdown()
        stopRecordingIfActive()
        mode = newMode
        if (mode != Mode.PHOTO) {
            closeFilterBar()
            closeQuickPanel()
        }
        updateModeUi()
        if (cameraProvider != null) bindUseCases()
    }

    private fun updateModeUi() {
        binding.scanOverlay.isVisible = mode == Mode.SCAN
        binding.recordIndicator.isVisible = mode == Mode.VIDEO && recording != null
        applyPreviewFilter()
        // 扫码模式隐藏快门；文档/视频模式快门改为红色（文档=启动扫描，视频=录制中）
        binding.shutterRing.isVisible = mode != Mode.SCAN
        binding.btnCapture.isVisible = mode != Mode.SCAN
        binding.btnCapture.isEnabled = mode != Mode.SCAN && !photoProcessing
        binding.btnCapture.background = if (mode == Mode.DOC || mode == Mode.VIDEO) {
            ContextCompat.getDrawable(this, R.drawable.bg_shutter_doc)
        } else {
            ContextCompat.getDrawable(this, R.drawable.bg_shutter_core)
        }
        // 扫码模式下闪光灯隐藏、滤镜/水印/定时禁用
        updateFlashState()
        binding.modePhoto.isSelected = mode == Mode.PHOTO
        binding.modeVideo.isSelected = mode == Mode.VIDEO
        binding.modeScan.isSelected = mode == Mode.SCAN
        binding.modeDoc.isSelected = mode == Mode.DOC
        updateTimerUi()
    }

    private fun updateWatermarkUi() {
        refreshControlStates()
        if (::binding.isInitialized) {
            binding.controlStrip.updateItem(stripItemFor(ControlKind.WATERMARK))
            binding.controlStrip.updateItem(stripItemFor(ControlKind.FILTER))
            refreshFilterRowStates()
            applyPreviewFilter()
        }
    }

    /**
     * 实时滤镜预览：给取景器图层设置 ColorMatrix 颜色滤镜（仅拍照模式）。
     * 与原图 / 强度的关系与 ImageProcessor.applyFilter 保持一致；LUT 滤镜用近似矩阵。
     */
    private fun applyPreviewFilter() {
        if (!::binding.isInitialized) return
        val filter = currentFilter
        val matrix = if (mode == Mode.PHOTO) {
            PreviewFilter.colorMatrixFor(filter, filterStrength / 100f)
        } else {
            null
        }
        if (mode == Mode.PHOTO && filter.lutAsset != null && filterStrength > 0 && matrix == null) {
            // LUT 近似矩阵首次需要解析 LUT 文件，放后台算，算好后自动刷新预览
            PreviewFilter.warmUpLut(this, filter) {
                if (!isDestroyed) applyPreviewFilter()
            }
        }
        previewPaint.colorFilter = matrix?.let { ColorMatrixColorFilter(it) }
        binding.previewView.setLayerType(View.LAYER_TYPE_HARDWARE, previewPaint)
    }

    private fun updateTimerUi() {
        refreshControlStates()
        if (::binding.isInitialized) binding.controlStrip.updateItem(stripItemFor(ControlKind.TIMER))
    }

    private fun updateShareState() {
        refreshControlStates()
    }

    // ---------------------------------------------------------------- 定时拍照

    private fun onCaptureClicked() {
        when (mode) {
            Mode.PHOTO -> {
                if (timerSeconds > 0) startCountdown() else capturePhoto()
            }
            Mode.VIDEO -> toggleRecording()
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

    // ---------------------------------------------------------------- 视频录制

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun toggleRecording() {
        val existing = recording
        if (existing != null) {
            try {
                existing.stop()
            } catch (_: Throwable) {
            }
            return
        }
        if (videoCapture == null) {
            toast(R.string.video_not_ready)
            return
        }
        if (!hasAudioPermission()) {
            recordStartPending = true
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        startRecording(recordWithAudio = true)
    }

    private fun startRecording(recordWithAudio: Boolean) {
        val video = videoCapture ?: return
        if (recording != null) return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "VID_$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/OmniCam")
        }
        val options = MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()
        try {
            var pending = video.output.prepareRecording(this, options)
            if (recordWithAudio) pending = pending.withAudioEnabled()
            recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        recordStartedAt = System.currentTimeMillis()
                        updateModeUi()
                        if (::binding.isInitialized) binding.recordIndicator.isVisible = true
                        startRecordTimer()
                    }
                    is VideoRecordEvent.Finalize -> {
                        val hadError = event.hasError()
                        recording = null
                        stopRecordTimer()
                        updateModeUi()
                        if (hadError) {
                            toast(getString(R.string.video_record_failed, event.error.toString()))
                        } else {
                            toast(R.string.video_saved)
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            recording = null
            toast(getString(R.string.video_record_failed, t.message ?: t.javaClass.simpleName))
        }
    }

    private fun startRecordTimer() {
        recordTimerJob?.cancel()
        recordTimerJob = lifecycleScope.launch {
            while (true) {
                val elapsed = ((System.currentTimeMillis() - recordStartedAt) / 1000).coerceAtLeast(0)
                val text = String.format(Locale.US, "● %02d:%02d", elapsed / 60, elapsed % 60)
                if (::binding.isInitialized) binding.recordIndicator.text = text
                delay(500L)
            }
        }
    }

    private fun stopRecordTimer() {
        recordTimerJob?.cancel()
        recordTimerJob = null
        if (::binding.isInitialized) binding.recordIndicator.isVisible = false
    }

    private fun stopRecordingIfActive() {
        recordStartPending = false
        try {
            recording?.stop()
        } catch (_: Throwable) {
        }
        recording = null
        stopRecordTimer()
    }

    // ---------------------------------------------------------------- 连拍

    /** 长按快门：连续拍 5 张（同样应用当前滤镜/水印）。 */
    private fun captureBurst() {
        val capture = imageCapture ?: return
        if (photoProcessing) return
        photoProcessing = true
        binding.btnCapture.isEnabled = false
        val filter = currentFilter
        val strength = filterStrength
        val wmEnabled = watermarkEnabled
        val wmText = watermarkText
        val wmPos = watermarkPosition
        val wmSize = watermarkSize
        val wmAlpha = watermarkAlpha
        toast(R.string.burst_running)
        lifecycleScope.launch {
            var saved = 0
            try {
                repeat(BURST_COUNT) {
                    val file = File(cacheDir, "burst_${System.currentTimeMillis()}_$it.jpg")
                    if (takeBurstShot(capture, file)) {
                        val uri = withContext(Dispatchers.IO) {
                            processAndSave(
                                file, filter, wmEnabled, wmText, strength / 100f,
                                wmPos, wmSize, wmAlpha
                            )
                        }
                        file.delete()
                        if (uri != null) {
                            saved++
                            saveLastPhotoUri(uri)
                            updateThumbnail(uri)
                            updateShareState()
                        }
                    } else {
                        file.delete()
                    }
                }
            } catch (t: Throwable) {
                toast(getString(R.string.capture_failed, t.message ?: t.javaClass.simpleName))
            } finally {
                photoProcessing = false
                binding.btnCapture.isEnabled = mode != Mode.SCAN
                if (saved > 0) showSavedSnackbar() else toast(R.string.save_failed)
            }
        }
    }

    private suspend fun takeBurstShot(capture: ImageCapture, file: File): Boolean =
        suspendCancellableCoroutine { cont ->
            val options = ImageCapture.OutputFileOptions.Builder(file).build()
            try {
                capture.takePicture(
                    options,
                    ContextCompat.getMainExecutor(this),
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onError(exception: ImageCaptureException) {
                            if (cont.isActive) cont.resume(false)
                        }
                    }
                )
            } catch (t: Throwable) {
                if (cont.isActive) cont.resume(false)
            }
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
        val wmPos = watermarkPosition
        val wmSize = watermarkSize
        val wmAlpha = watermarkAlpha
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
                                    processAndSave(
                                        file, filter, wmEnabled, wmText, strength / 100f,
                                        wmPos, wmSize, wmAlpha
                                    )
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
        strength: Float,
        wmPosition: Int,
        wmSizePercent: Int,
        wmAlphaPercent: Int
    ): Uri? {
        val decoded = ImageProcessor.decodeWithRotation(file.absolutePath) ?: return null
        var result = ImageProcessor.applyFilter(this, decoded, filter, strength)
        if (result !== decoded) decoded.recycle()
        if (aspectRatio == "1:1") {
            val squared = ImageProcessor.cropCenterSquare(result)
            if (squared !== result) result.recycle()
            result = squared
        }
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
            val watermarked = ImageProcessor.drawWatermark(
                result,
                lines,
                wmPosition,
                wmSizePercent / 100f,
                wmAlphaPercent / 100f
            )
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
            Mode.VIDEO -> getString(R.string.mode_video)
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
        watermarkPosition = prefs.getInt(AppPrefs.WATERMARK_POSITION, 0).coerceIn(0, 3)
        watermarkSize = prefs.getInt(AppPrefs.WATERMARK_SIZE, 100).coerceIn(50, 200)
        watermarkAlpha = prefs.getInt(AppPrefs.WATERMARK_ALPHA, 100).coerceIn(20, 100)
        gridEnabled = prefs.getBoolean(KEY_GRID, false)
        gridStyle = prefs.getInt(AppPrefs.GRID_STYLE, GridLevelOverlay.STYLE_THIRDS).coerceIn(0, 2)
        val savedTimer = prefs.getInt(KEY_TIMER, 0)
        timerSeconds = if (TIMER_OPTIONS.contains(savedTimer)) savedTimer else 0
        controlLayout = ControlLayout.deserialize(prefs.getString(KEY_CONTROL_LAYOUT, null))
        val savedLastFilter = prefs.getString(KEY_LAST_FILTER, null)
        lastNonNoneFilter = savedLastFilter?.let { n ->
            try { Filter.valueOf(n) } catch (t: Throwable) { null }
        }?.takeIf { it != Filter.NONE } ?: Filter.VINTAGE
        aspectRatio = prefs.getString(AppPrefs.ASPECT_RATIO, "4:3") ?: "4:3"
        hiddenFilters = (prefs.getString(AppPrefs.HIDDEN_FILTERS, "") ?: "")
            .split(',')
            .mapNotNull { n -> try { Filter.valueOf(n.trim()) } catch (t: Throwable) { null } }
            .toMutableSet()
        proEnabled = prefs.getBoolean(AppPrefs.PRO_ENABLED, false)
        proIso = prefs.getInt(AppPrefs.PRO_ISO, 400)
        proExposureNs = prefs.getLong(AppPrefs.PRO_EXPOSURE, 10_000_000L)
        proFocusDistance = prefs.getFloat(AppPrefs.PRO_FOCUS, 0f)
    }

    private fun persistSettings() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_FILTER, currentFilter.name)
            .putInt(KEY_FILTER_STRENGTH, filterStrength)
            .putBoolean(KEY_WATERMARK_ENABLED, watermarkEnabled)
            .putString(KEY_WATERMARK_TEXT, watermarkText)
            .putInt(AppPrefs.WATERMARK_POSITION, watermarkPosition)
            .putInt(AppPrefs.WATERMARK_SIZE, watermarkSize)
            .putInt(AppPrefs.WATERMARK_ALPHA, watermarkAlpha)
            .putBoolean(KEY_GRID, gridEnabled)
            .putInt(AppPrefs.GRID_STYLE, gridStyle)
            .putInt(KEY_TIMER, timerSeconds)
            .putString(KEY_LAST_FILTER, lastNonNoneFilter.name)
            .putString(AppPrefs.ASPECT_RATIO, aspectRatio)
            .putString(AppPrefs.HIDDEN_FILTERS, hiddenFilters.joinToString(",") { it.name })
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
        private const val PREFS = AppPrefs.NAME
        private const val KEY_LAST_PHOTO = AppPrefs.LAST_PHOTO
        private const val KEY_FILTER = AppPrefs.FILTER
        private const val KEY_FILTER_STRENGTH = AppPrefs.FILTER_STRENGTH
        private const val KEY_WATERMARK_ENABLED = AppPrefs.WATERMARK_ENABLED
        private const val KEY_WATERMARK_TEXT = AppPrefs.WATERMARK_TEXT
        private const val KEY_GRID = AppPrefs.GRID
        private const val KEY_TIMER = AppPrefs.TIMER
        private const val KEY_CONTROL_LAYOUT = AppPrefs.CONTROL_LAYOUT
        private const val KEY_LAST_FILTER = AppPrefs.LAST_FILTER
        private val TIMER_OPTIONS = intArrayOf(0, 3, 5, 10)
        private const val BURST_COUNT = 5
    }
}
