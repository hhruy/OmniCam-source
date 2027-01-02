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
    /** 叠在取景器图层上的画笔，colorFilter 为实时滤镜预览。 */
    private val previewPaint = Paint()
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
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 实时滤镜预览通过给预览图层设置 ColorMatrix 颜色滤镜实现，TextureView（COMPATIBLE）才支持
        binding.previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE

        binding.btnGrantPermission.setOnClickListener {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
        binding.modePhoto.setOnClickListener { setMode(Mode.PHOTO) }
        binding.modeScan.setOnClickListener { setMode(Mode.SCAN) }
        binding.modeDoc.setOnClickListener { setMode(Mode.DOC) }
        binding.btnCapture.setOnClickListener { onCaptureClicked() }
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
        binding.controlStrip.onSelected = { item -> stripSelectedId = item.id }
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
                    ControlKind.WATERMARK -> showWatermarkDialog()
                    ControlKind.TIMER -> showTimerDialog()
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
                    getString(R.string.value_filter_strength, currentFilter.label, filterStrength)
                } else {
                    currentFilter.label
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

    /** 把全部滤镜铺成 4 列网格（一次全部可见），当前滤镜高亮红色。 */
    private fun rebuildFilterRow() {
        binding.filterGrid.removeAllViews()
        for (f in Filter.values()) {
            val tv = TextView(this).apply {
                text = f.label
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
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
            }
            tv.setOnClickListener { selectFilter(f) }
            binding.filterGrid.addView(tv)
        }
        refreshFilterRowStates()
    }

    private fun refreshFilterRowStates() {
        val accent = Color.parseColor("#FFE53935")
        for (i in 0 until binding.filterGrid.childCount) {
            val tv = binding.filterGrid.getChildAt(i) as? TextView ?: continue
            val f = Filter.values().getOrNull(i) ?: continue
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
        when (kind) {
            ControlKind.FLASH -> toggleFlash()
            ControlKind.FLIP -> switchCamera()
            ControlKind.GRID -> toggleGrid()
            // 滤镜：展开/收起一排滤镜按钮
            ControlKind.FILTER -> toggleFilterBar()
            ControlKind.WATERMARK -> showWatermarkDialog()
            ControlKind.TIMER -> showTimerDialog()
            ControlKind.GALLERY_SCAN -> { closeMorePanel(); pickImageForScan() }
            ControlKind.HISTORY -> { closeMorePanel(); showScanHistoryDialog() }
            ControlKind.SHARE -> shareLastPhoto()
            ControlKind.SETTINGS -> { closeMorePanel(); showSettingsDialog() }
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
                ControlKind.WATERMARK -> watermarkEnabled
                ControlKind.TIMER -> timerSeconds > 0
                else -> false
            }
            val enabled = when (kind) {
                ControlKind.FLASH -> hasFlash && mode != Mode.SCAN
                ControlKind.FILTER, ControlKind.WATERMARK, ControlKind.TIMER -> photoMode
                ControlKind.SHARE -> lastPhotoUri() != null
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

    // ---- 统一设置：拍摄选项、水印、布局与恢复默认

    /** 统一设置入口：把分散在参数条和弹窗里的可自定义选项集中到一处。 */
    private fun showSettingsDialog() {
        val filterValue = stripItemFor(ControlKind.FILTER).valueText
        val watermarkValue = getString(if (watermarkEnabled) R.string.value_on else R.string.value_off)
        val timerValue = if (timerSeconds == 0) {
            getString(R.string.value_off)
        } else {
            getString(R.string.value_seconds, timerSeconds)
        }
        val gridValue = getString(if (gridEnabled) R.string.value_on else R.string.value_off)
        val layoutValue = getString(
            if (controlLayout == ControlLayout.DEFAULT) R.string.settings_default
            else R.string.settings_custom
        )
        val labels = arrayOf(
            "${getString(R.string.settings_filter)} · $filterValue",
            "${getString(R.string.settings_watermark)} · $watermarkValue",
            "${getString(R.string.settings_timer)} · $timerValue",
            "${getString(R.string.settings_grid)} · $gridValue",
            "${getString(R.string.edit_layout_title)} · $layoutValue",
            getString(R.string.settings_reset)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> showFilterDialog()
                    1 -> showWatermarkDialog()
                    2 -> showTimerDialog()
                    3 -> toggleGrid()
                    4 -> showEditLayoutDialog()
                    5 -> confirmResetSettings()
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun confirmResetSettings() {
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_reset)
            .setMessage(R.string.settings_reset_confirm)
            .setPositiveButton(R.string.settings_reset) { _, _ -> resetSettings() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** 只恢复拍摄与布局的自定义设置，不清除最近照片、扫码历史和相机权限。 */
    private fun resetSettings() {
        currentFilter = Filter.NONE
        filterStrength = 100
        watermarkEnabled = false
        watermarkText = ""
        gridEnabled = false
        timerSeconds = 0
        lastNonNoneFilter = Filter.VINTAGE
        controlLayout = ControlLayout.DEFAULT
        persistSettings()
        persistLayout()
        rebuildControls()
        updateGridUi()
        updateWatermarkUi()
        updateTimerUi()
        if (filterBarOpen) rebuildFilterRow()
        refreshFilterRowStates()
        toast(R.string.settings_reset_done)
    }

    // ---- 编辑布局：两个分组，每项可上移/下移/换组

    private fun showEditLayoutDialog() {
        var primary = controlLayout.primary.toMutableList()
        var more = controlLayout.more.toMutableList()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 8.dp, 12.dp, 0.dp)
        }
        val listRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            addView(listRoot)
        }
        container.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (360 * resources.displayMetrics.density).toInt()
            )
        )

        fun rebuild() {
            listRoot.removeAllViews()
            listRoot.addView(sectionLabel(R.string.edit_layout_section_primary))
            if (primary.isEmpty()) listRoot.addView(emptyHint())
            primary.forEachIndexed { i, kind -> listRoot.addView(itemRow(kind, i, primary, more, isPrimary = true) { rebuild() }) }
            listRoot.addView(sectionLabel(R.string.edit_layout_section_more))
            if (more.isEmpty()) listRoot.addView(emptyHint())
            more.forEachIndexed { i, kind -> listRoot.addView(itemRow(kind, i, primary, more, isPrimary = false) { rebuild() }) }
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.edit_layout_title)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.edit_layout_reset) { _, _ ->
                controlLayout = ControlLayout.DEFAULT
                persistLayout()
                rebuildControls()
                toast(R.string.edit_layout_saved)
            }
            .setPositiveButton(R.string.ok) { _, _ ->
                controlLayout = ControlLayout.sanitize(primary, more)
                persistLayout()
                rebuildControls()
                toast(R.string.edit_layout_saved)
            }
        rebuild()
        builder.show()
    }

    private fun sectionLabel(resId: Int): TextView = TextView(this).apply {
        text = getString(resId)
        setTextColor(Color.parseColor("#FFE53935"))
        textSize = 12f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(4.dp, 14.dp, 4.dp, 4.dp)
    }

    private fun emptyHint(): TextView = TextView(this).apply {
        text = getString(R.string.edit_layout_empty_hint)
        setTextColor(Color.parseColor("#80FFFFFF"))
        textSize = 12f
        setPadding(4.dp, 4.dp, 4.dp, 4.dp)
    }

    private fun itemRow(
        kind: ControlKind,
        index: Int,
        primary: MutableList<ControlKind>,
        more: MutableList<ControlKind>,
        isPrimary: Boolean,
        onChange: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, 2.dp, 0, 2.dp)
        }
        val icon = android.widget.ImageView(this).apply {
            setImageResource(kind.icon)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(28.dp, 28.dp).apply { marginEnd = 10.dp }
        }
        val label = TextView(this).apply {
            text = getString(kind.labelRes)
            setTextColor(Color.WHITE)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(icon)
        row.addView(label)
        row.addView(smallButton("↑") {
            val list = if (isPrimary) primary else more
            if (index > 0) {
                val k = list.removeAt(index)
                list.add(index - 1, k)
                onChange()
            }
        })
        row.addView(smallButton("↓") {
            val list = if (isPrimary) primary else more
            if (index < list.size - 1) {
                val k = list.removeAt(index)
                list.add(index + 1, k)
                onChange()
            }
        })
        row.addView(smallButton(if (isPrimary) "»" else "«") {
            val from = if (isPrimary) primary else more
            val to = if (isPrimary) more else primary
            val k = from.removeAt(index)
            to.add(k)
            onChange()
        })
        return row
    }

    private fun smallButton(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 16f
        gravity = android.view.Gravity.CENTER
        val out = android.util.TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, out, true)
        setBackgroundResource(out.resourceId)
        layoutParams = LinearLayout.LayoutParams(40.dp, 40.dp)
        setOnClickListener { onClick() }
        contentDescription = text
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
        mode = newMode
        if (mode != Mode.PHOTO) closeFilterBar()
        updateModeUi()
        if (cameraProvider != null) bindUseCases()
    }

    private fun updateModeUi() {
        binding.scanOverlay.isVisible = mode == Mode.SCAN
        applyPreviewFilter()
        // 扫码模式隐藏快门；文档模式快门改为红色（点击启动文档扫描）
        binding.shutterRing.isVisible = mode != Mode.SCAN
        binding.btnCapture.isVisible = mode != Mode.SCAN
        binding.btnCapture.isEnabled = mode != Mode.SCAN && !photoProcessing
        binding.btnCapture.background = if (mode == Mode.DOC) {
            ContextCompat.getDrawable(this, R.drawable.bg_shutter_doc)
        } else {
            ContextCompat.getDrawable(this, R.drawable.bg_shutter_core)
        }
        // 扫码模式下闪光灯隐藏、滤镜/水印/定时禁用
        updateFlashState()
        binding.modePhoto.isSelected = mode == Mode.PHOTO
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
        controlLayout = ControlLayout.deserialize(prefs.getString(KEY_CONTROL_LAYOUT, null))
        val savedLastFilter = prefs.getString(KEY_LAST_FILTER, null)
        lastNonNoneFilter = savedLastFilter?.let { n ->
            try { Filter.valueOf(n) } catch (t: Throwable) { null }
        }?.takeIf { it != Filter.NONE } ?: Filter.VINTAGE
    }

    private fun persistSettings() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_FILTER, currentFilter.name)
            .putInt(KEY_FILTER_STRENGTH, filterStrength)
            .putBoolean(KEY_WATERMARK_ENABLED, watermarkEnabled)
            .putString(KEY_WATERMARK_TEXT, watermarkText)
            .putBoolean(KEY_GRID, gridEnabled)
            .putInt(KEY_TIMER, timerSeconds)
            .putString(KEY_LAST_FILTER, lastNonNoneFilter.name)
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
        private const val KEY_CONTROL_LAYOUT = "control_layout"
        private const val KEY_LAST_FILTER = "last_non_none_filter"
        private val TIMER_OPTIONS = intArrayOf(0, 3, 5, 10)
    }
}
