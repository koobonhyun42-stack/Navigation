package com.finalproject.navigation

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.content.res.ColorStateList
import android.speech.RecognizerIntent
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.finalproject.navigation.databinding.ActivityMainBinding
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var yoloDetector: YoloDetector
    private lateinit var feedbackManager: FeedbackManager
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var videoAnalyzer: VideoAnalyzer

    private lateinit var voiceCommandManager: VoiceCommandManager
    private lateinit var powerSaveManager: PowerSaveManager
    private lateinit var fusedLocationClient: FusedLocationProviderClient

    private var isDetectionActive = true
    private var isPowerSaveMode = false

    private var lastTapTime = 0L
    private var tapCount = 0

    private val requiredPermissions = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.entries.all { it.value }
        if (allGranted) {
            Toast.makeText(this, "모든 권한이 허용되었습니다.", Toast.LENGTH_SHORT).show()
            initFeatures()
        } else {
            Toast.makeText(this, "카메라, 마이크, 위치 권한이 모두 필요합니다.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private val selectVideoLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val videoUri: Uri? = result.data?.data
            videoUri?.let { uri ->
                analyzeSelectedVideo(uri)
            }
        }
    }

    private val speechRecognizerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spokenText = matches?.firstOrNull()?.trim() ?: ""
            Log.d(TAG, "인식된 목적지: $spokenText")
            if (spokenText.isNotBlank()) {
                searchRouteFromCurrentLocation(spokenText)
            }
        }
    }

    companion object {
        private const val TAG = "MainActivity"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets()
        keepPrimaryLabelBelowStatusPanel()

        yoloDetector = YoloDetector(this)
        feedbackManager = FeedbackManager(this)
        videoAnalyzer = VideoAnalyzer(this, yoloDetector)
        cameraExecutor = Executors.newSingleThreadExecutor()
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        updateStatusPanel(emptyList())
        renderSystemState()

        voiceCommandManager = VoiceCommandManager(this) { command ->
            when (command) {
                VoiceCommandManager.Command.START -> {
                    isDetectionActive = true
                    feedbackManager.speak("보행 안내를 시작합니다.", FeedbackManager.SpeechPriority.HIGH)
                    runOnUiThread { renderSystemState() }
                }

                VoiceCommandManager.Command.PAUSE -> {
                    isDetectionActive = false
                    feedbackManager.speak("보행 안내를 일시 정지합니다.")
                    runOnUiThread {
                        clearDetectionDisplay()
                        renderSystemState()
                    }
                }

                VoiceCommandManager.Command.STATUS -> {
                    val mode = if (isPowerSaveMode) "절전 모드" else "일반 작동 모드"
                    feedbackManager.speak("현재 시스템은 $mode 입니다.")
                }

                VoiceCommandManager.Command.UNKNOWN -> {}
            }
        }

        voiceCommandManager.startListening()

        powerSaveManager = PowerSaveManager(this) { powerSave ->
            isPowerSaveMode = powerSave
            runOnUiThread { renderSystemState() }
        }

        binding.root.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                val currentTime = System.currentTimeMillis()
                if (currentTime - lastTapTime < 500) {
                    tapCount++
                } else {
                    tapCount = 1
                }
                lastTapTime = currentTime

                if (tapCount == 3) {
                    tapCount = 0

                    feedbackManager.speak("목적지를 말씀해 주세요.")
                    startDestinationRecognition()

                    return@setOnTouchListener true
                }
            }
            false
        }

        binding.btnSelectVideo.setOnClickListener {
            openVideoPicker()
        }

        checkAndRequestPermissions()
    }

    private fun checkAndRequestPermissions() {
        val missingPermissions = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            requestPermissionLauncher.launch(missingPermissions.toTypedArray())
        } else {
            initFeatures()
        }
    }

    private fun initFeatures() {
        startCamera()
        powerSaveManager.start()
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val cameraProvider: ProcessCameraProvider = cameraProviderFuture.get()

            // 분석용 프레임(ImageAnalysis 기본 4:3)과 같은 4:3 비율로 고정해야
            // OverlayView의 바운딩박스 좌표가 프리뷰 영상과 일치한다.
            val preview = Preview.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .build()
                )
                .build()
                .also {
                    it.setSurfaceProvider(binding.viewFinder.surfaceProvider)
                }

            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { imageProxy ->
                        if (!isDetectionActive || (isPowerSaveMode && System.currentTimeMillis() % 2 != 0L)) {
                            imageProxy.close()
                            return@setAnalyzer
                        }

                        val results = yoloDetector.detect(imageProxy)
                        val rotationDegrees = imageProxy.imageInfo.rotationDegrees
                        val isRotated = rotationDegrees == 90 || rotationDegrees == 270
                        val imgWidth = if (isRotated) imageProxy.height else imageProxy.width
                        val imgHeight = if (isRotated) imageProxy.width else imageProxy.height

                        runOnUiThread {
                            // 일시정지 직전에 분석을 시작한 프레임이 초기화된 화면에 다시 그려지지 않도록
                            // 화면 표시만 건너뛴다. (아래 processDetections 호출은 기존과 동일)
                            if (isDetectionActive) {
                                binding.overlayView.setResults(
                                    boundingBoxes = results,
                                    labelArray = yoloDetector.labels,
                                    imgWidth = imgWidth,
                                    imgHeight = imgHeight
                                )
                                updateStatusPanel(results)
                            }

                            val viewWidth = binding.viewFinder.width
                            val viewHeight = binding.viewFinder.height

                            feedbackManager.processDetections(results, viewWidth, viewHeight)
                        }

                        imageProxy.close()
                    }
                }

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this, cameraSelector, preview, imageAnalyzer
                )
            } catch (exc: Exception) {
                Log.e(TAG, "Camera binding failed", exc)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startDestinationRecognition() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "목적지를 말씀해 주세요")
        }
        try {
            speechRecognizerLauncher.launch(intent)
        } catch (e: Exception) {
            Log.e(TAG, "음성 인식 시작 실패", e)
        }
    }

    private fun searchRouteFromCurrentLocation(destinationText: String) {
        if (
            ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            feedbackManager.speak("위치 권한이 필요합니다.", FeedbackManager.SpeechPriority.NORMAL)
            return
        }

        feedbackManager.speak("${destinationText}로 경로를 검색합니다.", FeedbackManager.SpeechPriority.NORMAL)

        fusedLocationClient.lastLocation.addOnSuccessListener { lastLoc ->
            if (lastLoc != null) {
                requestPoiAndRoute(destinationText, lastLoc.latitude, lastLoc.longitude)
            } else {
                val tokenSource = CancellationTokenSource()
                fusedLocationClient.getCurrentLocation(
                    Priority.PRIORITY_HIGH_ACCURACY,
                    tokenSource.token
                ).addOnSuccessListener { currentLoc ->
                    if (currentLoc != null) {
                        requestPoiAndRoute(destinationText, currentLoc.latitude, currentLoc.longitude)
                    } else {
                        feedbackManager.speak("현재 위치를 가져올 수 없습니다.", FeedbackManager.SpeechPriority.NORMAL)
                    }
                }.addOnFailureListener { e ->
                    Log.e(TAG, "현재 위치 조회 실패", e)
                    feedbackManager.speak("현재 위치를 가져올 수 없습니다.", FeedbackManager.SpeechPriority.NORMAL)
                }
            }
        }.addOnFailureListener { e ->
            Log.e(TAG, "마지막 위치 조회 실패", e)
            feedbackManager.speak("위치 정보를 불러오는 중 오류가 발생했습니다.", FeedbackManager.SpeechPriority.NORMAL)
        }
    }

    private fun requestPoiAndRoute(
        destinationText: String,
        startLat: Double,
        startLng: Double
    ) {
        TMapClient.searchDestinationAndRoute(
            keyword = destinationText,
            startLat = startLat,
            startLng = startLng,
            onDestinationNotFound = {
                feedbackManager.speak("검색된 목적지가 없습니다. 다시 말씀해 주세요.", FeedbackManager.SpeechPriority.NORMAL)
            },
            onResult = { placeName, routeResponse ->
                if (routeResponse != null) {
                    val firstFeature = routeResponse.features?.firstOrNull()
                    val distance = firstFeature?.properties?.totalDistance ?: 0
                    val time = firstFeature?.properties?.totalTime ?: 0

                    val message = String.format(
                        Locale.KOREAN,
                        "%s까지 총 거리 %d미터, 예상 소요 시간 %d분입니다.",
                        placeName ?: destinationText,
                        distance,
                        time / 60
                    )
                    feedbackManager.speak(message, FeedbackManager.SpeechPriority.NORMAL)
                } else {
                    feedbackManager.speak("경로를 불러오는 데 실패했습니다.", FeedbackManager.SpeechPriority.NORMAL)
                }
            }
        )
    }

    /**
     * 카메라 영상은 화면 전체(시스템바 아래 포함)에 표시하고,
     * 상태 표시 영역과 하단 안내 영역만 시스템바·디스플레이 컷아웃을 피하도록 여백을 더한다.
     */
    private fun applySystemBarInsets() {
        val panelMargin = resources.getDimensionPixelSize(R.dimen.status_panel_margin)
        val guidePaddingBottom = resources.getDimensionPixelSize(R.dimen.bottom_guide_padding_bottom)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.statusPanel.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = bars.top + panelMargin
                val isRtl = binding.root.layoutDirection == View.LAYOUT_DIRECTION_RTL
                marginStart = (if (isRtl) bars.right else bars.left) + panelMargin
                marginEnd = (if (isRtl) bars.left else bars.right) + panelMargin
            }
            binding.bottomGuide.updatePadding(
                left = bars.left,
                right = bars.right,
                bottom = bars.bottom + guidePaddingBottom
            )
            windowInsets
        }
    }

    /**
     * 상단 상태 패널의 아래 경계를 OverlayView에 전달해, 대표 객체 라벨이 패널에 가려지지 않게 한다.
     * 패널 위치는 시스템바 여백 적용·회전 시 바뀔 수 있으므로 레이아웃이 바뀔 때마다 갱신한다.
     */
    private fun keepPrimaryLabelBelowStatusPanel() {
        val gap = 4f * resources.displayMetrics.density
        binding.statusPanel.addOnLayoutChangeListener { panel, _, _, _, _, _, _, _, _ ->
            binding.overlayView.setLabelTopLimit(panel.bottom - binding.overlayView.top + gap)
        }
    }

    /** 일시정지 시 화면 표시만 초기화한다: 바운딩박스를 지우고 상단 패널을 '감지 없음' 상태로 되돌린다. */
    private fun clearDetectionDisplay() {
        binding.overlayView.clear()
        updateStatusPanel(emptyList())
    }

    /** 상단 상태 표시등과 문구를 현재 탐지 상태(일시정지/절전/정상)에 맞게 표시한다. */
    private fun renderSystemState() {
        val (textRes, colorRes) = when {
            !isDetectionActive -> R.string.status_paused to R.color.status_paused
            isPowerSaveMode -> R.string.status_passive to R.color.status_passive
            else -> R.string.status_active to R.color.status_active
        }
        binding.tvStatus.setText(textRes)
        binding.statusDot.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
    }

    /** 인식 결과로 상단의 감지 객체 수와 가장 가까운 객체(종류·추정 거리)를 갱신한다. 표시 전용이다. */
    private fun updateStatusPanel(results: List<BoundingBox>) {
        binding.tvObjectCount.text = getString(R.string.status_object_count, results.size)

        val nearest = DetectionDisplay.nearest(results)
        binding.tvNearestObject.text = if (nearest != null) {
            getString(
                R.string.status_nearest_object,
                DetectionDisplay.displayName(nearest, yoloDetector.labels),
                nearest.distanceMeter
            )
        } else {
            getString(R.string.status_nearest_none)
        }
    }

    fun openVideoPicker() {
        val intent = Intent(Intent.ACTION_PICK).apply {
            type = "video/*"
        }
        selectVideoLauncher.launch(intent)
    }

    private fun analyzeSelectedVideo(videoUri: Uri) {
        cameraExecutor.execute {
            Log.d(TAG, "비디오 분석 시작: $videoUri")

            val videoResults = videoAnalyzer.analyzeVideo(
                videoUri = videoUri,
                intervalSeconds = 1.0f,
                onFrameAnalyzed = { boxes, frameWidth, frameHeight, timestamp ->
                    runOnUiThread {
                        binding.overlayView.setResults(
                            boundingBoxes = boxes,
                            labelArray = yoloDetector.labels,
                            imgWidth = frameWidth,
                            imgHeight = frameHeight
                        )
                        updateStatusPanel(boxes)
                        val viewWidth = binding.viewFinder.width
                        val viewHeight = binding.viewFinder.height
                        feedbackManager.processDetections(boxes, viewWidth, viewHeight)
                    }
                }
            )

            runOnUiThread {
                Toast.makeText(
                    this,
                    "분석 완료! 총 ${videoResults.size}개의 감지 결과가 있습니다.",
                    Toast.LENGTH_SHORT
                ).show()

                for (res in videoResults) {
                    val label = res.box.clsName.ifBlank { "Unknown" }
                    Log.d(
                        TAG,
                        "Timestamp: ${res.timestampMs}ms | 객체: $label | 거리: ${String.format(Locale.KOREAN, "%.2f", res.estimateDistanceMeter)}m"
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        yoloDetector.close()
        feedbackManager.shutdown()
        voiceCommandManager.destroy()
        powerSaveManager.stop()
    }
}