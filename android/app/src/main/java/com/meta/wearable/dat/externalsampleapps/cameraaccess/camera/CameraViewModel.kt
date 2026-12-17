/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 */

// CameraViewModel - DAT camera lifecycle, capture, and recording
//
// Drives the camera screen by exercising the SDK's camera lifecycle as explicit steps: create and
// start a DeviceSession, add and start a Stream, capture a photo or record video, stop the stream,
// end the session. Owns the screen-scoped pieces — the DeviceSession, its Stream, the on-device
// HEVC preview decoder, and the passthrough video recorder. The UI binds to the SDK's own
// DeviceSessionState / StreamState so the sample shows the real state machine.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.camera

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Log
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.Stream
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoFrame
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.DeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.DeviceSessionError
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.externalsampleapps.cameraaccess.BuildConfig
import com.meta.wearable.dat.externalsampleapps.cameraaccess.R
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.DetectionResult
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.HevcToI420
import android.graphics.PointF
import android.graphics.RectF
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.Detection
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.HandResult
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.TrackedObject
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking.Bbox
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking.BotSort
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking.Gmc
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.KeyframeSelector
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.Pt
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.HandTracker
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.I420ToBitmap
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.YoloDetector
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.v2.PatchTracker
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.v2.PossessionFilter
import com.meta.wearable.dat.externalsampleapps.cameraaccess.stream.AudioInputHandler
import com.meta.wearable.dat.externalsampleapps.cameraaccess.stream.HevcDecoder
import com.meta.wearable.dat.externalsampleapps.cameraaccess.stream.HevcParameterSetCollector
import com.meta.wearable.dat.externalsampleapps.cameraaccess.stream.RecordingResult
import com.meta.wearable.dat.externalsampleapps.cameraaccess.stream.StreamingService
import com.meta.wearable.dat.externalsampleapps.cameraaccess.stream.VideoRecorder
import com.meta.wearable.dat.externalsampleapps.cameraaccess.upload.EventMeta
import com.meta.wearable.dat.externalsampleapps.cameraaccess.upload.EventUploader
import com.meta.wearable.dat.externalsampleapps.cameraaccess.wearables.WearablesViewModel
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class CameraViewModel(
    application: Application,
    private val wearablesViewModel: WearablesViewModel,
) : AndroidViewModel(application) {

  companion object {
    private const val TAG = "CameraAccess:CameraViewModel"
    private const val PLACE_TAG = "Placement"
    // YOLO 테스트: 안경 → 폰 블루투스 대역폭과 폰 추론 속도를 고려해 MEDIUM(504x896) 15fps로 받는다.
    private const val FRAME_RATE = 15
    private val VIDEO_QUALITY = VideoQuality.MEDIUM
    /** BoT-SORT 1차 짝짓기·새 트랙 기준 점수 (ultralytics botsort.yaml 기본값 0.25). 화면 슬라이더로 조절 */
    const val DEFAULT_CONFIDENCE = 0.25f
    /** BoT-SORT 2차 짝짓기에 쓸 최소 점수 (YOLO에서 이 이상은 모두 받는다) */
    const val TRACK_LOW_THRESH = 0.1f
    /** 추적 좌표 기준 폭 (안경 MEDIUM 화질 504x896) */
    const val TRACK_REF_WIDTH = 504f
    /** 절전: 손이 이만큼 안 보이면 */
    private const val IDLE_AFTER_MS = 1000L
    /** 절전: YOLO를 이 프레임마다 1번 */
    private const val IDLE_YOLO_EVERY = 3L
    /** 놓기 후보 때 미리 찍은 사진을 PLACED 확정까지 기다리는 시간 */
    private const val PRECAPTURE_KEEP_MS = 3000L
    private const val KEYFRAME_WAIT_STEP_MS = 25L
    /** 서버로 보낼 고화질 사진의 긴 변 (서버 권장 2000px 안팎. 서버 검출은 960px로 줄여 보지만 외형 벡터는 원본에서 자름) */
    private const val HIRES_MAX_SIDE = 2000
    /** 키프레임을 고른 뒤 고화질 사진을 기다리는 최대 시간. 넘으면 스트림 키프레임을 대신 보낸다 */
    private const val HIRES_WAIT_MS = 10_000L
    private const val KEYFRAME_WAIT_MAX_MS = 500L
    private const val SESSION_STOP_TIMEOUT_MS = 5_000L
  }

  private class RecorderFrame(
      val data: ByteArray,
      val presentationTimeUs: Long,
      val width: Int,
      val height: Int,
      val isCodecConfig: Boolean,
  )

  private val deviceSelector: DeviceSelector = wearablesViewModel.deviceSelector

  private val _uiState = MutableStateFlow(CameraUiState())
  val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

  // MARK: - YOLO
  //
  // 안경 프레임(I420)을 받는 쪽은 바이트 복사만 하고, 변환·추론은 별도 스레드에서 한다.
  // 채널이 CONFLATED라 추론이 프레임보다 느리면 밀린 프레임은 버리고 가장 최근 것만 처리한다.

  /** 화면에 그릴 최신 프레임과 탐지 결과. */
  data class DetectionFrame(
      val bitmap: Bitmap,
      val result: DetectionResult,
      /** YOLO 탐지에 추적 ID를 붙인 것 */
      val objects: List<TrackedObject>,
      /** 손 추적 결과. 손 추적이 꺼져 있거나 모델 로드에 실패하면 null. */
      val hands: HandResult?,
      /** 추적 ID → 내려놓음 상태 (기억 번호, 상태, 기억 목록이면 놓은 시각) */
      val placement: Map<Int, PlacementDetector.ObjectStatus>,
      /** YUV → 비트맵 변환 시간 */
      val convertMs: Float,
      /** 프레임 하나 처리에 든 전체 시간 (변환 + YOLO + 손) */
      val totalMs: Float,
      val detectFps: Float,
      val streamFps: Float,
      /** 손 주변 확대 탐지 시간 (손이 없으면 0) */
      val roiMs: Float = 0f,
      /** v2: 추적 ID → (손에 있음, 놓여 있음, 사라짐) 확률 */
      val probs: Map<Int, FloatArray> = emptyMap(),
      /** 절전으로 이번 프레임은 YOLO를 건너뜀 (물체 박스는 이전 프레임 것) */
      val yoloSkipped: Boolean = false,
  )

  private class RawFrame(val data: ByteArray, val width: Int, val height: Int)

  /** 내려놓음 이벤트 기록 (화면 표시용). 대표 프레임을 못 고른 이벤트는 thumbnail/path가 null */
  data class PlacementLog(
      val timeText: String,
      val key: Int,
      val label: String,
      val type: PlacementDetector.EventType,
      val reason: String,
      val handSide: String?,
      val score: Float?,
      val candidates: Int,
      val thumbnail: Bitmap?,
      val path: String?,
  )

  private val _placementLogs = MutableStateFlow<List<PlacementLog>>(emptyList())
  val placementLogs: StateFlow<List<PlacementLog>> = _placementLogs.asStateFlow()

  private fun addLog(log: PlacementLog) {
    _placementLogs.update { (listOf(log) + it).take(5) }
  }

  /**
   * 서버가 sessionId + objectKey로 같은 물체를 묶는다. objectKey는 PlacementDetector를 새로 만들 때 1부터 다시 시작하므로,
   * PlacementDetector와 같은 수명(이 ViewModel = 앱을 켠 동안)에 하나를 만들어 쓴다.
   */
  private val sessionId: String = java.util.UUID.randomUUID().toString()

  /** 폰마다 고정된 ID (처음 실행 때 만들어 저장). 서버가 sessionId와 함께 기기를 구분한다 */
  private val deviceId: String = EventMeta.deviceId(application)

  /** 이벤트 서버 전송. local.properties의 event_server_url이 비어 있으면 보내지 않고 파일만 저장한다 */
  private val uploader: EventUploader? =
      BuildConfig.EVENT_SERVER_URL.takeIf { it.isNotBlank() }?.let {
        EventUploader(application, it, BuildConfig.EVENT_SERVER_TOKEN, viewModelScope)
      }

  /** 안경으로 찍은 고화질 원본을 긴 변 HIRES_MAX_SIDE로 줄인 JPEG (박스·글자 없음) */
  private class HiresPhoto(val jpeg: ByteArray, val width: Int, val height: Int)

  /** PLACED 확정 순간 찍기 시작한 고화질 사진 (eventId별). 키프레임을 고른 뒤 saveKeyframe이 꺼내 쓴다 */
  private val hiresPhotos = java.util.concurrent.ConcurrentHashMap<String, Deferred<HiresPhoto?>>()

  /**
   * 안경으로 고화질 사진을 찍기 시작한다. v1은 PLACED 확정 때, v2는 놓기 후보(손을 떼기 시작한 순간)에 바로 찍는다.
   * 서버가 이 사진 전체에서 물건을 찾고 외형 벡터를 만든다. 실패하면 null → 스트림 키프레임을 대신 보낸다.
   */
  private fun captureHires(eventId: String, key: Int) {
    val t0 = android.os.SystemClock.elapsedRealtime()
    hiresPhotos[eventId] =
        viewModelScope.async {
          var photo: PhotoData? = null
          stream
              ?.capturePhoto()
              ?.onSuccess { photo = it }
              ?.onFailure { error, _ -> Log.w(PLACE_TAG, "hires capture failed key=$key: ${error.description}") }
          val p = photo
          logEvent("-", if (p == null) "HIRES_FAIL" else "HIRES_OK", key, "", t0 + EventMeta.epochOffset(), eventId, "")
          if (p == null) return@async null
          withContext(Dispatchers.Default) {
            val bmp = decodePhoto(p) ?: return@withContext null
            val s = (HIRES_MAX_SIDE.toFloat() / maxOf(bmp.width, bmp.height)).coerceAtMost(1f)
            val out =
                if (s < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true)
                else bmp
            val jpeg =
                java.io.ByteArrayOutputStream().use {
                  out.compress(Bitmap.CompressFormat.JPEG, 90, it)
                  it.toByteArray()
                }
            Log.i(
                PLACE_TAG,
                "hires key=$key ${bmp.width}x${bmp.height} -> ${out.width}x${out.height} " +
                    "${jpeg.size / 1024}KB in ${android.os.SystemClock.elapsedRealtime() - t0}ms",
            )
            HiresPhoto(jpeg, out.width, out.height).also {
              if (out !== bmp) out.recycle()
              bmp.recycle()
            }
          }
        }
  }

  private fun clock(): String =
      java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.KOREA).format(java.util.Date())

  /**
   * 고른 대표 프레임을 저장한다: 원본 JPEG + 정보 JSON (앱 외부 파일 폴더 keyframes/).
   * 서버 주소가 설정되어 있으면 같은 JSON을 meta로 서버에 보낸다 (PLACED). keyframe은 안경 고화질 원본이고
   * box는 그 사진 좌표로 늘린 값이다. 고화질 사진이 없으면 지금까지처럼 스트림 프레임과 스트림 박스를 보낸다.
   * 화면에는 박스를 그린 작은 사진을 띄운다.
   */
  private fun saveKeyframe(sel: KeyframeSelector.Selection) {
    val e = sel.event
    val f = sel.frame
    val uv = swapUV
    val time = clock()
    val offset = EventMeta.epochOffset()
    viewModelScope.launch(Dispatchers.IO) {
      try {
        val bmp = I420ToBitmap.convert(f.data, f.width, f.height, uv) ?: return@launch
        val k = f.frameW / f.width // 기준 → 실제 배율의 역수
        val box = f.objects.getValue(e.key).first
        val real = RectF(box.left / k, box.top / k, box.right / k, box.bottom / k)
        val dir = getApplication<Application>().getExternalFilesDir("keyframes")
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS", java.util.Locale.US).format(java.util.Date())
        val name = "${stamp}_${e.label}_key${e.key}"
        var path: String? = null
        if (dir != null) {
          val jpg = java.io.File(dir, "$name.jpg")
          jpg.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
          val s = sel.scores
          // confidence: 키프레임에서 이 물체 박스의 YOLO 원래 점수 (scores.confidence는 정규화된 품질 점수라 다름)
          val yoloScore = f.objects.getValue(e.key).second
          val json =
              EventMeta.base(e, sessionId, deviceId, offset, confidence = yoloScore)
                  .put("releaseEpochMs", e.releaseMs + offset)
                  .put("releaseToConfirmMs", e.confirmMs - e.releaseMs)
                  .put("frameAfterReleaseMs", f.timeMs - e.releaseMs)
                  .put("box", org.json.JSONArray(listOf(real.left, real.top, real.right, real.bottom)))
                  .put("imageSize", org.json.JSONArray(listOf(f.width, f.height)))
                  .put("candidates", sel.candidateCount)
                  .put(
                      "scores",
                      org.json.JSONObject()
                          .put("total", s.total.toDouble())
                          .put("confidence", s.confidence.toDouble())
                          .put("sharpness", s.sharpness.toDouble())
                          .put("headStill", s.headStill.toDouble())
                          .put("unoccluded", s.unoccluded.toDouble())
                          .put("stability", s.stability.toDouble())
                          .put("context", s.context.toDouble()),
                  )
          // 놓은 시각 (서버 새 형식의 필수 항목. 받은 시각이 아니라 놓은 시각)
          json.put("timestampMs", e.releaseMs + offset)
          val hires = hiresPhotos.remove(e.eventId)?.let { withTimeoutOrNull(HIRES_WAIT_MS) { it.await() } }
          val hiresBox =
              hires?.let {
                EventMeta.scaleBox(
                    floatArrayOf(real.left, real.top, real.right, real.bottom), f.width, f.height, it.width, it.height)
              }
          val sendJpg =
              if (hires != null && hiresBox != null) {
                // 스트림 값은 박스 변환 확인용으로 남긴다 (서버는 쓰지 않고 저장만 함)
                json.put("streamBox", json.get("box")).put("streamImageSize", json.get("imageSize"))
                json.put("box", org.json.JSONArray(hiresBox.map { it.toDouble() }))
                json.put("imageSize", org.json.JSONArray(listOf(hires.width, hires.height)))
                java.io.File(dir, "${name}_hires.jpg").apply { writeBytes(hires.jpeg) }
              } else {
                Log.w(PLACE_TAG, "no hires photo key=${e.key} (photo=${hires != null}), sending stream keyframe")
                jpg
              }
          java.io.File(dir, "$name.json").writeText(json.toString(2))
          path = sendJpg.absolutePath
          // 서버에는 사진과 놓은 시각만 보낸다 (eventId는 다시 보낼 때 서버가 같은 이벤트를 두 번 저장하지 않게 하는 용도).
          // 박스·점수 등 나머지는 폰의 json 파일에만 남긴다. 다시 집음·사라짐·다시 찾음은 보내지 않는다
          uploader?.enqueue(
              org.json.JSONObject().put("eventId", e.eventId).put("timestampMs", e.releaseMs + offset),
              sendJpg,
          )
        }
        // 화면용: 박스를 그린 축소본
        val thumb = Bitmap.createScaledBitmap(bmp, bmp.width / 3, bmp.height / 3, true)
        val c = android.graphics.Canvas(thumb)
        val paint =
            android.graphics.Paint().apply {
              style = android.graphics.Paint.Style.STROKE
              strokeWidth = 3f
              color = android.graphics.Color.YELLOW
            }
        c.drawRect(real.left / 3, real.top / 3, real.right / 3, real.bottom / 3, paint)
        bmp.recycle()
        Log.i(
            PLACE_TAG,
            "keyframe saved key=${e.key} ${e.label} score=${"%.2f".format(sel.scores.total)} " +
                "after=${f.timeMs - e.releaseMs}ms candidates=${sel.candidateCount} -> $path",
        )
        addLog(PlacementLog(time, e.key, e.label, e.type, e.reason, e.handSide, sel.scores.total, sel.candidateCount, thumb, path))
      } catch (t: Throwable) {
        Log.e(PLACE_TAG, "keyframe save failed", t)
      }
    }
  }

  private val _detectionFrame = MutableStateFlow<DetectionFrame?>(null)
  val detectionFrame: StateFlow<DetectionFrame?> = _detectionFrame.asStateFlow()

  private val _detectorError = MutableStateFlow<String?>(null)
  val detectorError: StateFlow<String?> = _detectorError.asStateFlow()

  @Volatile var confidenceThreshold: Float = DEFAULT_CONFIDENCE

  /** I420의 U/V 순서가 반대일 때(색이 뒤바뀌어 보일 때) 켠다. */
  @Volatile var swapUV: Boolean = false

  /** 손 추적(MediaPipe) 사용 여부. 끄면 YOLO만 돌아서 속도를 비교해 볼 수 있다. */
  @Volatile var handsEnabled: Boolean = true

  /** 판단 엔진: true면 v2(PossessionFilter), false면 v1(PlacementDetector). 둘 다 돌려 CSV에 남기고 고른 쪽만 사진·서버에 쓴다 */
  @Volatile var useV2: Boolean = true

  /**
   * 손 주변 확대 탐지. 손에 쥔 작은 물건을 더 잘 찾지만, 폰 CPU에서 손이 보이는 프레임마다 60~70ms가 더 들어
   * 처리 속도가 초당 약 8장에서 5장으로 떨어진다 (2026-12 갤럭시 S22 Ultra 측정). 그래서 기본은 끔
   */
  @Volatile var handZoom: Boolean = false

  /** 손도 들고 있는 물건도 없을 때 YOLO를 3프레임에 1번만 돌린다 */
  @Volatile var powerSave: Boolean = true

  // MARK: - 평가 로그 (CSV)
  // 앱 외부 파일 폴더 logs/에 앱을 켤 때마다 두 파일을 만든다. tools/eval.py가 tools/label.html의 라벨과 맞춰 채점한다.
  //   *_frames.csv: 처리한 프레임마다 한 줄 (시각, 단계별 ms, 탐지·손 수, 절전 여부)
  //   *_events.csv: v1·v2 이벤트 모두, v2 놓기 후보, 고화질 촬영 결과, 스트림 시작
  private val logStamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
  private val frameCsv by lazy {
    csv("frames", "epochMs,convertMs,yoloMs,handMs,roiMs,totalMs,yoloSkipped,detections,roiDetections,hands,maxHeld")
  }
  private val eventCsv by lazy { csv("events", "epochMs,engine,type,key,label,refEpochMs,eventId,reason") }
  private var frameRows = 0

  private fun csv(kind: String, header: String): java.io.PrintWriter? =
      getApplication<Application>().getExternalFilesDir("logs")?.let { dir ->
        java.io.PrintWriter(java.io.File(dir, "${logStamp}_$kind.csv").bufferedWriter()).apply {
          println(header)
          flush()
        }
      }

  /** refEpochMs: 이벤트는 놓은 시각, 후보는 후보 시각, 고화질은 촬영 시작 시각 */
  private fun logEvent(engine: String, type: String, key: Int, label: String, refEpochMs: Long?, eventId: String, reason: String) {
    val pw = eventCsv ?: return
    synchronized(pw) {
      pw.println(
          listOf(System.currentTimeMillis(), engine, type, key, label, refEpochMs ?: "", eventId, "\"${reason.replace("\"", "'")}\"")
              .joinToString(","))
      pw.flush()
    }
  }

  private fun logFrame(
      epochMs: Long,
      convertMs: Float,
      yoloMs: Float,
      handMs: Float,
      roiMs: Float,
      totalMs: Float,
      skipped: Boolean,
      detections: Int,
      roiDetections: Int,
      hands: Int,
      maxHeld: Float,
  ) {
    val pw = frameCsv ?: return
    pw.println(
        "$epochMs,%.1f,%.1f,%.1f,%.1f,%.1f,%d,%d,%d,%d,%.3f"
            .format(java.util.Locale.US, convertMs, yoloMs, handMs, roiMs, totalMs, if (skipped) 1 else 0, detections, roiDetections, hands, maxHeld))
    if (++frameRows % 30 == 0) pw.flush()
  }

  private val rawFrames = Channel<RawFrame>(Channel.CONFLATED)
  private var detector: YoloDetector? = null
  private var roiDetector: YoloDetector? = null
  private var handTracker: HandTracker? = null
  // decoderLock으로 보호 (샘플의 미리보기 디코더와 같은 방식)
  private var yoloDecoder: HevcToI420? = null
  private var streamFrameCount = 0
  private var streamFpsWindowStart = 0L
  @Volatile private var streamFps = 0f

  private var session: DeviceSession? = null
  private var retrySessionJob: Job? = null
  private var retryAfterSessionStop = false
  private var camera: Camera? = null
  private var stream: Stream? = null

  // Recording pieces. The single compressed-HEVC stream feeds both the on-screen decoder and the
  // passthrough MP4 writer.
  private val audioInputHandler = AudioInputHandler(application)
  private val videoRecorder = VideoRecorder(application, viewModelScope)

  // Preview decode runs off the main thread; single-threaded so frames stay in order.
  private val frameDispatcher = Dispatchers.Default.limitedParallelism(1)

  // Recording muxes on a serialized dispatcher fed by an unbounded channel, so it never stalls the
  // live preview and keeps frames in order.
  private val recorderDispatcher = Dispatchers.Default.limitedParallelism(1)
  private val recorderChannel = Channel<RecorderFrame>(Channel.UNLIMITED)

  // Guards decoder create/teardown so a frame can't bind a new decoder to a Surface that
  // setSurface(null) just released — the @Volatile refs alone can't fix that check-then-act.
  private val decoderLock = Any()

  // @Volatile: single refs shared by the frame-collector and main threads, nulled at teardown.
  @Volatile private var hevcDecoder: HevcDecoder? = null
  @Volatile private var decoderSurface: Surface? = null

  // Accumulates the stream's HEVC parameter sets (VPS/SPS/PPS) so a recording (or decoder) started
  // mid-stream can be primed with a complete format. The SDK emits the VPS once at stream start, so
  // a partial set yields an unfinalizable file ("Missing codec specific data"). Internally
  // synchronized.
  private val csdCollector = HevcParameterSetCollector()

  private var sessionStateJob: Job? = null
  private var sessionErrorJob: Job? = null
  private var videoJob: Job? = null
  private var streamStateJob: Job? = null
  private var streamErrorJob: Job? = null

  init {
    // 인식 처리 루프 (CV v2). 프레임마다:
    //   변환 → [YOLO 전체 화면 ∥ 손 ∥ 손 주변 확대 YOLO (이전 프레임 손 위치)] 동시 실행 → 합치기 → 추적
    //   → 판단 (v1·v2 둘 다 돌려 CSV에 남기고, 화면·사진·서버에는 useV2로 고른 쪽만 쓴다) → 대표 프레임·고화질 사진
    // 절전: 손이 IDLE_AFTER_MS 넘게 안 보이고 들고 있거나 놓는 중인 물건도 없으면 YOLO를 IDLE_YOLO_EVERY 프레임에 1번만 돌린다.
    // 손 없이는 물건을 놓을 수 없으므로 손이 다시 보이면 바로 매 프레임으로 돌아온다.
    viewModelScope.launch(Dispatchers.Default) {
      val app = getApplication<Application>()
      val det =
          try {
            // best_rect.onnx는 팀 내부 가중치라 커밋하지 않는다 (tools/export_v2.py로 생성). 없으면 레포의 best.onnx(640x640)로 돈다
            runCatching { YoloDetector(app, "best_rect.onnx") }
                .getOrElse {
                  Log.w(TAG, "best_rect.onnx 없음, best.onnx로 대신 탐지: ${it.message}")
                  YoloDetector(app, "best.onnx")
                }
                .also { detector = it }
          } catch (e: Exception) {
            Log.e(TAG, "YOLO model load failed", e)
            _detectorError.value = "모델 로드 실패: ${e.message}"
            return@launch
          }
      Log.i(TAG, "YOLO model loaded ${det.inputW}x${det.inputH}, labels=${det.labels}")
      // 손 주변 확대 탐지 (없어도 나머지는 돈다)
      val roiDet =
          try {
            YoloDetector(app, "best_roi.onnx", threads = 2).also { roiDetector = it }
          } catch (e: Exception) {
            Log.e(TAG, "ROI model load failed", e)
            null
          }
      // 첫 추론은 느리므로 빈 프레임으로 미리 돌려 둔다 (워밍업).
      try {
        val warm = Bitmap.createBitmap(504, 896, Bitmap.Config.ARGB_8888)
        repeat(8) {
          val r = det.detect(warm, confidenceThreshold)
          Log.i(TAG, "YOLO warmup ${it + 1}: inference ${"%.0f".format(r.inferenceMs)} ms, pre ${"%.0f".format(r.preMs)} ms")
        }
        roiDet?.let { d -> repeat(4) { d.detectRegions(warm, listOf(RectF(100f, 300f, 388f, 588f)), confidenceThreshold) } }
        warm.recycle()
      } catch (e: Exception) {
        Log.e(TAG, "YOLO warmup failed", e)
        _detectorError.value = "워밍업 추론 실패: ${e.message}"
      }
      // 손 추적 모델 (실패해도 YOLO는 계속 돌린다)
      val hands =
          try {
            HandTracker(app).also { handTracker = it }
          } catch (e: Throwable) {
            Log.e(TAG, "Hand model load failed", e)
            _detectorError.value = "손 모델 로드 실패: ${e.message}"
            null
          }
      if (hands != null) Log.i(TAG, "Hand landmarker loaded")
      // 세 모델을 각자 한 줄(스레드)에서 동시에 돌린다. 폰 CPU가 이미 꽉 차 있어 차례로 돌릴 때와 속도는 비슷하다
      // (프레임당 약 125ms, 2026-12 측정). GPU로 옮기면 이득이 생긴다
      val yoloLane = Dispatchers.Default.limitedParallelism(1)
      val handLane = Dispatchers.Default.limitedParallelism(1)
      val roiLane = Dispatchers.Default.limitedParallelism(1)
      var lastDone = 0L
      var fps = 0f
      // 물체 추적: BoT-SORT (+ 카메라 움직임 보정)
      // 안경이 화질을 바꾸면 프레임 크기가 504x896 ↔ 360x640으로 바뀌므로(비율은 같음),
      // 추적은 항상 폭 504 기준 좌표에서 하고 화면에 그릴 때 실제 크기로 되돌린다.
      val botSort = BotSort()
      val gmc = Gmc()
      val trails = HashMap<Int, ArrayDeque<PointF>>()
      // 내려놓음 판단 + 대표 프레임 선택 (모두 기준 좌표에서)
      val placement = PlacementDetector()
      val possession = PossessionFilter()
      val patches = PatchTracker()
      val keyframes = KeyframeSelector()
      val lastStates = HashMap<Int, PlacementDetector.State>()
      // 놓기 후보 때 미리 시작한 고화질 촬영 (eventId → 시작 시각). PRECAPTURE_KEEP_MS 안에 PLACED가 안 되면 버린다
      val precaptures = HashMap<String, Long>()
      var prevHandBoxes = emptyList<RectF>()
      var lastHandMs = 0L
      var lastFrameMs = 0L
      var frameNo = 0L
      var shiftX = 0f // YOLO를 건너뛴 프레임의 머리 움직임을 모아 둔다
      var shiftY = 0f
      var last: DetectionFrame? = null
      for (frame in rawFrames) {
        val tStart = android.os.SystemClock.elapsedRealtimeNanos()
        val now = android.os.SystemClock.elapsedRealtime()
        val off = EventMeta.epochOffset()
        if (now - lastFrameMs > 2000) logEvent("-", "STREAM_START", 0, "", null, "", "${frame.width}x${frame.height}")
        lastFrameMs = now
        val bitmap = I420ToBitmap.convert(frame.data, frame.width, frame.height, swapUV) ?: continue
        val convertMs = (android.os.SystemClock.elapsedRealtimeNanos() - tStart) / 1e6f
        val k = TRACK_REF_WIDTH / bitmap.width // 실제 → 기준 좌표
        val shift = gmc.estimate(frame.data, frame.width, frame.height)
        shiftX += shift[0] * k
        shiftY += shift[1] * k
        frameNo++
        val skip =
            powerSave &&
                !possession.busy &&
                !keyframes.busy &&
                precaptures.isEmpty() &&
                now - lastHandMs > IDLE_AFTER_MS &&
                frameNo % IDLE_YOLO_EVERY != 0L
        val regions =
            if (roiDet == null || skip || !handZoom) emptyList()
            else prevHandBoxes.map { YoloDetector.handRegion(it) }.let {
              // 두 손이 겹치면 한 번에 (두 손으로 쥔 물건)
              if (it.size == 2 && RectF.intersects(it[0], it[1])) listOf(RectF(it[0]).apply { union(it[1]) }) else it
            }
        var roiMs = 0f
        val perceived =
            try {
              coroutineScope {
                val y = if (skip) null else async(yoloLane) { det.detect(bitmap, TRACK_LOW_THRESH) }
                val h = if (hands != null && handsEnabled) async(handLane) { hands.detect(bitmap) } else null
                val r =
                    if (regions.isEmpty()) null
                    else
                        async(roiLane) {
                          val t0 = android.os.SystemClock.elapsedRealtimeNanos()
                          // BoT-SORT는 점수 낮은 탐지(0.1~기준)도 2차 짝짓기에 쓰므로 낮게 받아 둔다 (ultralytics track과 같음)
                          roiDet!!.detectRegions(bitmap, regions, TRACK_LOW_THRESH).also {
                            roiMs = (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1e6f
                          }
                        }
                Triple(y?.await(), h?.await(), r?.await().orEmpty())
              }
            } catch (e: Exception) {
              Log.e(TAG, "inference failed", e)
              _detectorError.value = "추론 실패: ${e.message}"
              continue
            }
        val (full, handResult, roiDets) = perceived
        prevHandBoxes = handResult?.hands.orEmpty().map { it.box }
        if (prevHandBoxes.isNotEmpty()) lastHandMs = now

        if (full == null) {
          // 절전 프레임: 손만 새로 그린다
          val totalMs = (android.os.SystemClock.elapsedRealtimeNanos() - tStart) / 1e6f
          last?.let { _detectionFrame.value = it.copy(bitmap = bitmap, hands = handResult, totalMs = totalMs, yoloSkipped = true) }
          logFrame(now + off, convertMs, 0f, handResult?.inferenceMs ?: 0f, 0f, totalMs, true, 0, 0, prevHandBoxes.size, 0f)
          continue
        }
        val dets = YoloDetector.merge(full.detections, roiDets)
        val result = full.copy(detections = dets)
        val tTrack = android.os.SystemClock.elapsedRealtimeNanos()
        val sx = shiftX
        val sy = shiftY
        shiftX = 0f
        shiftY = 0f
        botSort.trackHighThresh = confidenceThreshold
        botSort.newTrackThresh = confidenceThreshold
        val tracks =
            botSort.update(
                dets.map { d ->
                  BotSort.Input(
                      Bbox(d.box.left * k, d.box.top * k, d.box.right * k, d.box.bottom * k),
                      d.score,
                      d.classId,
                  )
                },
                now,
                sx,
                sy,
            )
        trails.keys.retainAll(tracks.mapTo(HashSet()) { it.id })
        // 이동 경로도 카메라 움직임만큼 옮겨서, 화면에는 "물체 자체의 움직임"만 남게 한다
        if (sx != 0f || sy != 0f) {
          for (trail in trails.values) for (p in trail) p.offset(sx, sy)
        }
        val objects =
            tracks.map { t ->
              val b = t.box
              val box = RectF(b.left / k, b.top / k, b.right / k, b.bottom / k)
              val trail = trails.getOrPut(t.id) { ArrayDeque() }
              trail.addLast(PointF((b.left + b.right) / 2, (b.top + b.bottom) / 2))
              while (trail.size > 20) trail.removeFirst()
              TrackedObject(
                  t.id,
                  Detection(t.classId, det.labels.getOrElse(t.classId) { "class${t.classId}" }, t.score, box),
                  trail.map { PointF(it.x / k, it.y / k) },
                  now - t.startMs,
              )
            }
        val trackMs = (android.os.SystemClock.elapsedRealtimeNanos() - tTrack) / 1e6f

        // 내려놓음 판단 (v1·v2 같은 입력)
        val handObs =
            handResult?.hands.orEmpty().map { h ->
              PlacementDetector.HandObs(h.id, h.side, h.landmarks.map { Pt(it.x * k, it.y * k) })
            }
        val handBoxes =
            handObs.map { h ->
              Bbox(h.landmarks.minOf { it.x }, h.landmarks.minOf { it.y }, h.landmarks.maxOf { it.x }, h.landmarks.maxOf { it.y })
            }
        val objs =
            tracks.map { t ->
              val b = t.box
              PlacementDetector.ObjectObs(
                  t.id,
                  t.classId,
                  det.labels.getOrElse(t.classId) { "class${t.classId}" },
                  t.score,
                  b,
                  // YOLO 넥 특징으로 만든 외형 벡터 (실제 프레임 좌표로 되돌려 요청)
                  det.embed(RectF(b.left / k, b.top / k, b.right / k, b.bottom / k)),
              )
            }
        val pr1 = placement.update(now, objs, handObs, sx, sy)
        val pr2 =
            possession.update(now, objs, handObs, sx, sy, frame.width * k, frame.height * k) { key, b ->
              patches.find(key, frame.data, frame.width, frame.height, Bbox(b.left / k, b.top / k, b.right / k, b.bottom / k))
                  ?.let { Bbox(it.left * k, it.top * k, it.right * k, it.bottom * k) }
            }
        // 손이 닿지 않은 채 보이는 물건의 모습을 패치로 기억해 둔다 (탐지가 끊기면 PatchTracker로 찾는다)
        for (s in pr2.statuses) {
          if (s.state == PlacementDetector.State.HELD || s.state == PlacementDetector.State.CONTACT) continue
          val b = tracks.firstOrNull { it.id == s.trackId }?.box ?: continue
          if (handBoxes.any { it.left < b.right && b.left < it.right && it.top < b.bottom && b.top < it.bottom }) continue
          patches.remember(s.key, frame.data, frame.width, frame.height, Bbox(b.left / k, b.top / k, b.right / k, b.bottom / k))
        }
        for (e in pr1.events) logEvent("v1", e.type.name, e.key, e.label, e.releaseMs + off, e.eventId, e.reason)
        for (e in pr2.events) logEvent("v2", e.type.name, e.key, e.label, e.releaseMs + off, e.eventId, e.reason)
        for (c in possession.candidates) logEvent("v2", "CANDIDATE", c.key, c.label, c.atMs + off, c.eventId, "")
        val useV2 = this@CameraViewModel.useV2
        if (useV2) {
          for (c in possession.candidates) {
            precaptures[c.eventId] = now
            captureHires(c.eventId, c.key)
          }
        }
        precaptures.entries.removeAll { (id, t) ->
          (now - t > PRECAPTURE_KEEP_MS).also { if (it) hiresPhotos.remove(id)?.cancel() }
        }
        val pr = if (useV2) pr2 else pr1
        val stateByTrack = pr.statuses.associateBy { it.trackId }
        val reidLog = if (useV2) possession.reidLog else placement.reidLog
        if (reidLog.isNotEmpty()) Log.i(PLACE_TAG, "reid candidates: ${reidLog.joinToString()}")
        for (s in pr.statuses) {
          if (lastStates[s.key] != s.state) {
            Log.i(PLACE_TAG, "obj key=${s.key} #${s.trackId} ${s.label}: ${lastStates[s.key]} -> ${s.state}")
            lastStates[s.key] = s.state
          }
        }
        for (e in pr.events) {
          Log.i(
              PLACE_TAG,
              "EVENT ${if (useV2) "v2" else "v1"} ${e.type} key=${e.key} #${e.trackId} ${e.label} hand=${e.handSide} " +
                  "release→confirm ${e.confirmMs - e.releaseMs}ms visible=${e.visibleAtConfirm} (${e.reason})",
          )
          when (e.type) {
            PlacementDetector.EventType.PLACED -> {
              lastStates[e.key] = PlacementDetector.State.PLACED
              keyframes.onPlaced(e, now)
              // v2는 놓기 후보 때 이미 찍기 시작했다 (같은 eventId)
              if (precaptures.remove(e.eventId) == null || !hiresPhotos.containsKey(e.eventId)) captureHires(e.eventId, e.key)
            }
            PlacementDetector.EventType.PICKED_UP -> {
              lastStates[e.key] = PlacementDetector.State.HELD
              addLog(PlacementLog(clock(), e.key, e.label, e.type, e.reason, e.handSide, null, 0, null, null))
            }
            PlacementDetector.EventType.UNCERTAIN -> {
              lastStates[e.key] = PlacementDetector.State.UNCERTAIN
              addLog(PlacementLog(clock(), e.key, e.label, e.type, e.reason, e.handSide, null, 0, null, null))
            }
            PlacementDetector.EventType.REIDENTIFIED -> {
              addLog(PlacementLog(clock(), e.key, e.label, e.type, e.reason, null, null, 0, null, null))
            }
          }
        }
        // 대표 프레임 후보 기록 (원본 I420 배열을 그대로 참조). v2는 패치로만 찾은 물건도 후보에 넣는다
        val keyByTrack = pr.statuses.associate { it.trackId to it.key }
        val seen = tracks.mapNotNull { t -> keyByTrack[t.id]?.let { it to (t.box to t.score) } }.toMap().toMutableMap()
        if (useV2) for ((key, b) in possession.patchSeen) seen.putIfAbsent(key, b to 0.5f)
        val rec =
            KeyframeSelector.FrameRec(
                timeMs = now,
                data = frame.data,
                width = frame.width,
                height = frame.height,
                frameW = frame.width * k,
                frameH = frame.height * k,
                objects = seen,
                handBoxes = handBoxes,
                headShift = KeyframeSelector.shiftMagnitude(sx, sy),
                sharpness = KeyframeSelector.sharpness(frame.data, frame.width, frame.height),
            )
        val (picks, misses) = keyframes.addFrame(rec)
        for (sel in picks) saveKeyframe(sel)
        for (m in misses) {
          Log.i(PLACE_TAG, "keyframe miss key=${m.event.key} ${m.event.label}: ${m.reason}")
          hiresPhotos.remove(m.event.eventId)?.cancel() // 키프레임 없는 PLACED는 보내지 않는다
          addLog(PlacementLog(clock(), m.event.key, m.event.label, m.event.type, m.reason, m.event.handSide, null, 0, null, null))
        }

        val totalMs = (android.os.SystemClock.elapsedRealtimeNanos() - tStart) / 1e6f
        if (lastDone > 0) {
          val inst = 1000f / (now - lastDone).coerceAtLeast(1)
          fps = if (fps == 0f) inst else fps * 0.8f + inst * 0.2f
        }
        lastDone = now
        val probs = if (useV2) pr2.statuses.mapNotNull { s -> possession.probabilities(s.key)?.let { s.trackId to it } }.toMap() else emptyMap()
        val f = DetectionFrame(bitmap, result, objects, handResult, stateByTrack, convertMs, totalMs, fps, streamFps, roiMs, probs, false)
        last = f
        _detectionFrame.value = f
        logFrame(
            now + off,
            convertMs,
            full.preMs + full.inferenceMs,
            handResult?.inferenceMs ?: 0f,
            roiMs,
            totalMs,
            false,
            full.detections.size,
            roiDets.size,
            prevHandBoxes.size,
            probs.values.maxOfOrNull { it[0] } ?: 0f,
        )
        if (objects.isNotEmpty() || !handResult?.hands.isNullOrEmpty()) {
          Log.d(
              TAG,
              "detect ${"%.0f".format(full.inferenceMs)}ms pre ${"%.0f".format(full.preMs)}ms roi ${"%.0f".format(roiMs)}ms/${regions.size} " +
                  "conv ${"%.0f".format(convertMs)}ms track ${"%.1f".format(trackMs)}ms " +
                  "total ${"%.0f".format(totalMs)}ms raw ${full.detections.size}+${roiDets.size} " +
                  "gmc ${"%.0f".format(sx)},${"%.0f".format(sy)} " +
                  objects.joinToString { "#${it.id} ${it.detection.label} ${"%.2f".format(it.detection.score)}" } +
                  (handResult?.let { hr ->
                    " | hands ${"%.0f".format(hr.inferenceMs)}ms " +
                        hr.hands.joinToString {
                          "#${it.id} ${it.side} ${"%.2f".format(it.sideScore)} " +
                              "x=${"%.2f".format(it.trail.last().x / bitmap.width)}"
                        }
                  } ?: ""),
          )
        }
      }
    }

    videoRecorder.setAudioInputHandler(audioInputHandler)

    // Drain recording frames off the preview thread.
    viewModelScope.launch(recorderDispatcher) {
      for (frame in recorderChannel) {
        videoRecorder.writeCompressedFrame(
            frame.data,
            frame.presentationTimeUs,
            frame.width,
            frame.height,
            frame.isCodecConfig,
        )
      }
    }

    // 녹화 파일의 첫 프레임 시각 (eval.py가 라벨 시각을 이벤트 시각에 맞추는 기준)
    viewModelScope.launch {
      videoRecorder.hasStartedWriting.collect { if (it) logEvent("-", "REC_START", 0, "", null, "", "") }
    }

    // Mirror the recorder's intent/elapsed into UI state.
    viewModelScope.launch {
      videoRecorder.isRecording.collect { recording ->
        _uiState.update { it.copy(isRecording = recording) }
      }
    }
    viewModelScope.launch {
      videoRecorder.recordingElapsedSeconds.collect { seconds ->
        _uiState.update { it.copy(recordingElapsedSeconds = seconds) }
      }
    }
    viewModelScope.launch {
      videoRecorder.audioActive.collect { active ->
        if (!active && videoRecorder.isRecording.value && _uiState.value.includeAudioInStream) {
          _uiState.update { it.copy(includeAudioInStream = false) }
        }
      }
    }

    // Keyed on the same predicate the scaffold navigates on, so a cancelled unregistration — which
    // reverts to REGISTERED — leaves an in-flight session untouched.
    viewModelScope.launch {
      wearablesViewModel.uiState
          .map { it.isRegistered }
          .distinctUntilChanged()
          .collect { isRegistered -> if (!isRegistered) handleUnregistered() }
    }

    viewModelScope.launch {
      deviceSelector.activeDeviceFlow().distinctUntilChanged().collect {
        _uiState.update { state -> state.copy(isDATAppUpdateRequired = false) }
      }
    }
  }

  // MARK: - Surface

  fun setSurface(surface: Surface?) {
    synchronized(decoderLock) {
      decoderSurface = surface
      if (surface == null) {
        hevcDecoder?.stop()
        hevcDecoder = null
      }
    }
  }

  // MARK: - Lifecycle step 1: session

  /** Creates and starts a [DeviceSession] (no stream yet). */
  fun startSession() {
    if (_uiState.value.hasSession) return
    _uiState.update { it.copy(isDATAppUpdateRequired = false) }
    Wearables.createSession(deviceSelector)
        .onSuccess { created ->
          session = created
          // Subscribe before start() so no initial transitions are missed.
          observeSession(created)
          _uiState.update { it.copy(sessionState = DeviceSessionState.STARTING) }
          created.start()
        }
        .onFailure { error, _ ->
          Log.e(TAG, "Failed to start session: ${error.description}")
          _uiState.update {
            it.copy(
                isDATAppUpdateRequired =
                    it.isDATAppUpdateRequired ||
                        error == DeviceSessionError.DAT_APP_ON_THE_GLASSES_UPDATE_REQUIRED,
            )
          }
          wearablesViewModel.setRecentError(error.getLocalizedDescription(getApplication()))
          cleanupSession()
        }
  }

  /** Stops the session that delivered the one-shot update error, then starts a fresh one. */
  fun retrySession() {
    if (session == null) {
      startSession()
      return
    }
    if (retrySessionJob?.isActive == true) return

    val current = session ?: return
    retryAfterSessionStop = true
    if (current.state.value == DeviceSessionState.STOPPED) {
      // The SDK has already reached its terminal state; there may be no new observer emission.
      _uiState.update { it.copy(sessionState = DeviceSessionState.STOPPED) }
      handleSessionStopped(current)
      return
    }

    retrySessionJob = viewModelScope.launch {
      if (
          current.state.value != DeviceSessionState.STOPPED &&
              current.state.value != DeviceSessionState.STOPPING
      ) {
        current.stop()
      }
      val stopped =
          withTimeoutOrNull(SESSION_STOP_TIMEOUT_MS) {
            current.state.first { it == DeviceSessionState.STOPPED }
          }
      if (stopped == null && current.state.value != DeviceSessionState.STOPPED) {
        retryAfterSessionStop = false
        retrySessionJob = null
        Log.e(TAG, "Timed out waiting for the session to stop before retrying")
        // Leave the recovery CTA available to retry; the next tap can wait for an already-stopping
        // session without issuing a second stop request.
        wearablesViewModel.setRecentError(
            getApplication<Application>().getString(R.string.error_session_retry_stop_timeout),
        )
        return@launch
      }
    }
  }

  /**
   * Ends the device session. The stream and any in-progress recording are not torn down here
   * directly — stopping the session drives the SDK's stream to a terminal state, which the
   * stream-state collector observes (see [onStreamTerminated]) to stop recording and release stream
   * resources.
   */
  fun endSession() {
    retryAfterSessionStop = false
    retrySessionJob?.cancel()
    retrySessionJob = null
    _uiState.update { it.copy(isDATAppUpdateRequired = false) }
    val current = session ?: return
    _uiState.update { it.copy(sessionState = DeviceSessionState.STOPPING) }
    current.stop()
  }

  private fun observeSession(session: DeviceSession) {
    sessionStateJob = viewModelScope.launch {
      session.state.collect { state ->
        _uiState.update { it.copy(sessionState = state) }
        if (state == DeviceSessionState.STOPPED) {
          handleSessionStopped(session)
        }
      }
    }
    sessionErrorJob?.cancel()
    sessionErrorJob = viewModelScope.launch {
      session.errors.collect { error ->
        // All session errors surface through the snackbar, including
        // DAT_APP_ON_THE_GLASSES_UPDATE_REQUIRED, which the SDK delivers as a one-shot event.
        Log.e(TAG, "Session error: ${error.description}")
        _uiState.update {
          it.copy(
              isDATAppUpdateRequired =
                  it.isDATAppUpdateRequired ||
                      error == DeviceSessionError.DAT_APP_ON_THE_GLASSES_UPDATE_REQUIRED,
          )
        }
        wearablesViewModel.setRecentError(error.getLocalizedDescription(getApplication()))
      }
    }
  }

  private fun handleSessionStopped(stoppedSession: DeviceSession) {
    if (session !== stoppedSession) return
    val shouldRetry = retryAfterSessionStop
    retryAfterSessionStop = false
    cleanupSession()
    if (shouldRetry) startSession()
  }

  private fun cleanupSession() {
    sessionStateJob?.cancel()
    sessionStateJob = null
    session = null
  }

  // MARK: - Lifecycle step 2: stream (preview)

  /**
   * Starts the camera stream (preview). Requires an active session. Camera permission is checked
   * first (a query, no redirect); if it isn't granted, the actual request — which redirects to the
   * Meta AI app — is deferred to [confirmCameraPermissionRedirect] so the app-switch is confirmed.
   */
  fun startStreaming() {
    if (!_uiState.value.isSessionActive) {
      wearablesViewModel.setRecentError(
          getApplication<Application>().getString(R.string.error_start_session_first),
      )
      return
    }
    if (stream != null || _uiState.value.isStartingStream) return
    _uiState.update { it.copy(isStartingStream = true) }
    viewModelScope.launch {
      try {
        Wearables.checkPermissionStatus(Permission.CAMERA)
            .onSuccess { status ->
              if (status == PermissionStatus.Granted) {
                beginStream()
              } else {
                _uiState.update { it.copy(showCameraPermissionRedirectConfirm = true) }
              }
            }
            .onFailure { error, _ ->
              Log.e(TAG, "Failed to check camera permission: ${error.description}")
              wearablesViewModel.setRecentError(error.getLocalizedDescription(getApplication()))
            }
      } finally {
        _uiState.update { it.copy(isStartingStream = false) }
      }
    }
  }

  /** Confirmed from the permission prompt: requests camera access, then starts the stream. */
  fun confirmCameraPermissionRedirect(
      requestPermission: suspend (Permission) -> PermissionStatus,
  ) {
    _uiState.update { it.copy(showCameraPermissionRedirectConfirm = false) }
    if (!_uiState.value.isSessionActive || stream != null) return
    viewModelScope.launch {
      val status = requestPermission(Permission.CAMERA)
      if (status == PermissionStatus.Granted) {
        beginStream()
      } else {
        wearablesViewModel.setRecentError(
            getApplication<Application>().getString(R.string.error_camera_permission_denied),
        )
      }
    }
  }

  fun cancelCameraPermissionRedirect() {
    _uiState.update { it.copy(showCameraPermissionRedirectConfirm = false) }
  }

  private fun beginStream() {
    val current = session ?: return
    if (stream != null) return
    // Foreground service keeps the stream/recording alive while backgrounded.
    StreamingService.start(getApplication())
    current
        .addCamera(
            StreamConfiguration(
                videoQuality = VIDEO_QUALITY,
                frameRate = FRAME_RATE,
                // 압축 HEVC를 받아 앱에서 직접 디코드한다 (HevcToI420 → YOLO).
                // compressVideo = false(SDK가 YUV로 디코드)는 MockDevice 에뮬레이터 테스트에서
                // 디코드는 되지만 videoStream으로 프레임이 오지 않아 쓰지 않는다.
                compressVideo = true,
            ),
        )
        .onSuccess { addedCamera ->
          camera = addedCamera
          val added = addedCamera.stream
          stream = added
          // Subscribe before start() so no initial transitions are missed.
          setupStreamListeners(added)
          _uiState.update { it.copy(streamState = StreamState.STARTING) }
          added.start().onFailure { error, _ ->
            Log.e(TAG, "Failed to start stream: ${error.description}")
            wearablesViewModel.setRecentError(error.getLocalizedDescription(getApplication()))
            // A failed start leaves the stream attached and the FGS running — tear both down so the
            // UI doesn't stick at STARTING, matching the addCamera() failure path below.
            clearStreamResources()
          }
        }
        .onFailure { error, _ ->
          Log.e(TAG, "Failed to add camera: ${error.description}")
          StreamingService.stop(getApplication())
          wearablesViewModel.setRecentError(error.getLocalizedDescription(getApplication()))
        }
  }

  /** Stops the camera stream but keeps the [DeviceSession] connected. */
  fun stopStreaming() {
    val current = camera ?: return
    _uiState.update { it.copy(streamState = StreamState.STOPPING) }
    current.stop()
    // The stream-state collector converges teardown when STOPPED/CLOSED arrives.
  }

  private fun setupStreamListeners(stream: Stream) {
    videoJob =
        viewModelScope.launch(frameDispatcher) {
          stream.videoStream.collect { handleVideoFrame(it) }
        }
    streamStateJob = viewModelScope.launch {
      // state replays its current value (STOPPED) on subscribe, and we subscribe before start().
      var hasBeenActive = false
      stream.state.collect { state ->
        _uiState.update { it.copy(streamState = state) }
        val isTerminal = state == StreamState.STOPPED || state == StreamState.CLOSED
        if (!isTerminal) {
          if (!hasBeenActive && _uiState.value.includeAudioInStream) {
            viewModelScope.launch {
              try {
                videoRecorder.prewarmGlassesAudio()
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                Log.e(TAG, "stream-active glasses audio prewarm failed", e)
              }
            }
          }
          hasBeenActive = true
        } else if (hasBeenActive) {
          hasBeenActive = false
          onStreamTerminated()
        }
      }
    }
    streamErrorJob = viewModelScope.launch {
      stream.errorStream.collect { error ->
        Log.e(TAG, "Stream error: ${error.description}")
        wearablesViewModel.setRecentError(error.getLocalizedDescription(getApplication()))
      }
    }
  }

  private var videoFrameCount = 0L

  private fun handleVideoFrame(videoFrame: VideoFrame) {
    videoFrameCount++
    if (videoFrameCount <= 3 || videoFrameCount % 100 == 0L) {
      Log.i(
          TAG,
          "videoFrame #$videoFrameCount ${videoFrame.width}x${videoFrame.height} " +
              "compressed=${videoFrame.isCompressed} config=${videoFrame.isCodecConfig} " +
              "bytes=${videoFrame.buffer.remaining()}",
      )
    }
    if (!videoFrame.isCompressed) {
      handleRawFrame(videoFrame)
      return
    }

    val buffer = videoFrame.buffer
    val width = videoFrame.width
    val height = videoFrame.height
    val presentationTimeUs = videoFrame.presentationTimeUs

    val byteArray = ByteArray(buffer.remaining())
    val originalPosition = buffer.position()
    buffer.get(byteArray)
    buffer.position(originalPosition)

    // Accumulate the parameter sets so a recording (or decoder) started after stream start can be
    // primed with a complete VPS+SPS+PPS set.
    csdCollector.offer(byteArray)

    // Feed the preview decoder first so recorder muxing never delays it.
    // Lazily create the decoder once a Surface is available; it renders directly to it. Prime it
    // with the cached config in case the surface arrived after the config frame. Guarded so a
    // concurrent setSurface(null) can't leave a decoder bound to a released Surface.
    synchronized(decoderLock) {
      val surface = decoderSurface
      if (hevcDecoder == null && surface != null) {
        hevcDecoder =
            HevcDecoder().also { decoder ->
              decoder.start(width, height, surface)
              csdCollector.complete()?.let { decoder.decodeFrame(it, 0) }
            }
      }
      // Feed under the lock so teardown can't null the decoder between check and feed.
      hevcDecoder?.decodeFrame(byteArray, presentationTimeUs)

      // YOLO용 디코더: HEVC → ImageReader → I420 → YOLO 루프
      var yolo = yoloDecoder
      if (yolo != null && (yolo.width != width || yolo.height != height)) {
        yolo.release()
        yolo = null
      }
      if (yolo == null) {
        yolo =
            HevcToI420(width, height) { data, w, h ->
              rawFrames.trySend(RawFrame(data, w, h))
            }
        csdCollector.complete()?.let { yolo.decode(it, 0, isConfig = true) }
        yoloDecoder = yolo
      }
      yolo.decode(byteArray, presentationTimeUs, videoFrame.isCodecConfig)
    }
    if (!videoFrame.isCodecConfig) countStreamFrame()

    // Hand off to the recorder thread; never blocks the preview.
    if (videoRecorder.isRecording.value) {
      recorderChannel.trySend(
          RecorderFrame(byteArray, presentationTimeUs, width, height, videoFrame.isCodecConfig),
      )
    }

    if (!videoFrame.isCodecConfig && !_uiState.value.hasReceivedFirstFrame) {
      _uiState.update { it.copy(hasReceivedFirstFrame = true) }
    }
  }

  /** 디코드된 YUV 프레임: 버퍼만 복사해 YOLO 루프로 넘긴다 (SDK가 버퍼를 다시 쓸 수 있으므로). */
  private fun handleRawFrame(videoFrame: VideoFrame) {
    val buffer = videoFrame.buffer
    val bytes = ByteArray(buffer.remaining())
    val pos = buffer.position()
    buffer.get(bytes)
    buffer.position(pos)
    rawFrames.trySend(RawFrame(bytes, videoFrame.width, videoFrame.height))
    countStreamFrame()

    if (!_uiState.value.hasReceivedFirstFrame) {
      Log.i(TAG, "first raw frame ${videoFrame.width}x${videoFrame.height}, ${bytes.size} bytes")
      _uiState.update { it.copy(hasReceivedFirstFrame = true) }
    }
  }

  /** 안경에서 초당 몇 프레임이 들어오는지 센다. */
  private fun countStreamFrame() {
    val now = android.os.SystemClock.elapsedRealtime()
    if (streamFpsWindowStart == 0L) streamFpsWindowStart = now
    streamFrameCount++
    if (now - streamFpsWindowStart >= 1000) {
      streamFps = streamFrameCount * 1000f / (now - streamFpsWindowStart)
      streamFrameCount = 0
      streamFpsWindowStart = now
    }
  }

  private fun onStreamTerminated() {
    // Finalize an in-progress recording before releasing the foreground service / wake lock, so the
    // MP4 mux on Dispatchers.IO isn't cut off when the stream stops while backgrounded.
    viewModelScope.launch {
      if (_uiState.value.isRecording) {
        stopVideoRecording()
      }
      try {
        videoRecorder.releaseGlassesAudioPrewarm()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "onStreamTerminated glasses audio release failed", e)
      }
      clearStreamResources()
    }
  }

  private fun clearStreamResources() {
    videoJob?.cancel()
    videoJob = null
    streamStateJob?.cancel()
    streamStateJob = null
    streamErrorJob?.cancel()
    streamErrorJob = null
    synchronized(decoderLock) {
      hevcDecoder?.stop()
      hevcDecoder = null
      yoloDecoder?.release()
      yoloDecoder = null
    }
    csdCollector.reset()
    _detectionFrame.value = null
    streamFrameCount = 0
    streamFpsWindowStart = 0L
    streamFps = 0f
    StreamingService.stop(getApplication())
    // STOPPED is restartable, so only stop() detaches the capability; without it the next
    // addCamera() fails with "a capability of this type is already active". Stopping the camera
    // cascades to its stream child.
    stopCamera(camera)
    camera = null
    stream = null
    _uiState.update { it.copy(streamState = StreamState.STOPPED, hasReceivedFirstFrame = false) }
  }

  /**
   * Stops the camera by closing it. Accepting a [java.io.Closeable] parameter satisfies the
   * AutoCloseableUse detector, which skips methods that take an AutoCloseable argument — the camera
   * outlives any single `use {}` block, so it is stopped explicitly here rather than auto-closed.
   */
  private fun stopCamera(capability: java.io.Closeable?) {
    capability?.close()
  }

  // MARK: - Capture

  fun capturePhoto() {
    if (_uiState.value.isCapturingPhoto || !_uiState.value.isStreaming) return
    _uiState.update { it.copy(isCapturingPhoto = true) }
    viewModelScope.launch {
      stream
          ?.capturePhoto()
          ?.onSuccess { photoData ->
            // Decode/rotate is CPU-bound and blocking; keep it off the main thread so capture
            // doesn't jank the UI. Resumes on main for the state update.
            val bitmap = withContext(Dispatchers.Default) { decodePhoto(photoData) }
            if (bitmap != null) {
              _uiState.update {
                it.copy(isCapturingPhoto = false, activePreview = CapturePreview.Photo(bitmap))
              }
            } else {
              _uiState.update { it.copy(isCapturingPhoto = false) }
              wearablesViewModel.setRecentError(
                  getApplication<Application>().getString(R.string.error_photo_capture_failed),
              )
            }
          }
          ?.onFailure { error, _ ->
            Log.e(TAG, "Failed to capture photo: ${error.description}")
            _uiState.update { it.copy(isCapturingPhoto = false) }
            wearablesViewModel.setRecentError(error.getLocalizedDescription(getApplication()))
          } ?: _uiState.update { it.copy(isCapturingPhoto = false) }
    }
  }

  // MARK: - Recording

  fun toggleRecording(requestRecordAudioPermission: suspend () -> Boolean) {
    if (_uiState.value.isRecording) {
      viewModelScope.launch { stopVideoRecording() }
    } else {
      startVideoRecording(requestRecordAudioPermission)
    }
  }

  fun startVideoRecording(requestRecordAudioPermission: suspend () -> Boolean) {
    if (!_uiState.value.isStreaming || _uiState.value.isRecording) return
    viewModelScope.launch {
      // Request the mic permission only when sound-in-video is on; record video-only if it's off or
      // the user declines. The prompt appears in context on the first record with the mic on.
      val includeAudio = _uiState.value.includeAudioInStream && requestRecordAudioPermission()
      if (!_uiState.value.isStreaming || _uiState.value.isRecording) return@launch
      // If the user wanted sound but denied the mic, reflect it so the mic icon doesn't stay "on".
      if (_uiState.value.includeAudioInStream && !includeAudio) {
        _uiState.update { it.copy(includeAudioInStream = false) }
      }
      videoRecorder.setIncludeAudio(includeAudio)
      val audioEnabled = videoRecorder.startRecording(csdCollector.complete())
      // Glasses HFP audio may be unavailable even with the mic on; flip the icon off so it doesn't
      // imply audio is being captured.
      if (includeAudio && !audioEnabled) {
        _uiState.update { it.copy(includeAudioInStream = false) }
      }
    }
  }

  suspend fun stopVideoRecording() {
    if (!_uiState.value.isRecording) return
    // The writer starts on the first keyframe. If stop lands just before that frame, wait briefly
    // so even a quick recording finalizes to a file instead of being discarded.
    var waited = 0L
    while (!videoRecorder.hasStartedWriting.value && waited < KEYFRAME_WAIT_MAX_MS) {
      delay(KEYFRAME_WAIT_STEP_MS)
      waited += KEYFRAME_WAIT_STEP_MS
    }
    when (val result = videoRecorder.stopRecording()) {
      is RecordingResult.Completed ->
          _uiState.update { it.copy(activePreview = CapturePreview.Video(result.uri)) }
      RecordingResult.NoRecording ->
          wearablesViewModel.setRecentError(
              getApplication<Application>().getString(R.string.error_recording_too_short),
          )
      RecordingResult.Failed ->
          wearablesViewModel.setRecentError(
              getApplication<Application>().getString(R.string.error_recording_save_failed),
          )
    }
  }

  fun toggleMic() {
    if (!_uiState.value.isStreaming || _uiState.value.isRecording) return
    val enabled = !_uiState.value.includeAudioInStream
    _uiState.update { it.copy(includeAudioInStream = enabled) }
    viewModelScope.launch {
      try {
        if (enabled) videoRecorder.prewarmGlassesAudio()
        else videoRecorder.releaseGlassesAudioPrewarm()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e(TAG, "toggleMic glasses audio prewarm/release failed", e)
      }
    }
  }

  // MARK: - Dismissers

  fun dismissCapturePreview() {
    val preview = _uiState.value.activePreview
    _uiState.update { it.copy(activePreview = null) }
    if (preview is CapturePreview.Video) {
      // The clip lives in the cache dir, exposed as a FileProvider content URI; delete through the
      // resolver so it resolves back to the real cache file (the URI's path is the provider
      // mapping,
      // not a filesystem path). Photos are held in memory — nothing on disk to clean up.
      viewModelScope.launch(Dispatchers.IO) {
        runCatching {
          getApplication<Application>().contentResolver.delete(preview.uri, null, null)
        }
            .onFailure { Log.w(TAG, "Failed to delete temp recording", it) }
      }
    }
  }

  // MARK: - Photo decoding

  private fun decodePhoto(photo: PhotoData): Bitmap? =
      when (photo) {
        is PhotoData.Bitmap -> photo.bitmap
        is PhotoData.HEIC -> decodeWithOrientation(photo.data)
      }

  // The glasses store orientation in an EXIF tag that BitmapFactory/ImageDecoder don't apply for
  // HEIC, so read TAG_ORIENTATION and rotate — otherwise the preview and shared image are sideways.
  private fun decodeWithOrientation(data: ByteBuffer): Bitmap? {
    val buffer = data.duplicate().apply { rewind() }
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)

    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    if (bitmap == null || bitmap.width == 0 || bitmap.height == 0) {
      bitmap?.recycle()
      Log.e(TAG, "Failed to decode captured photo")
      return null
    }

    val matrix = exifOrientationMatrix(bytes)
    if (matrix.isIdentity) return bitmap

    // Rotating allocates a second full-size bitmap; recycle the source, and fall back to the
    // unrotated image if the device is too low on memory to make the copy.
    return try {
      Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
        bitmap.recycle()
      }
    } catch (e: OutOfMemoryError) {
      Log.e(TAG, "Failed to rotate captured photo", e)
      bitmap
    }
  }

  private fun exifOrientationMatrix(bytes: ByteArray): Matrix {
    val orientation =
        try {
          ByteArrayInputStream(bytes).use { input ->
            ExifInterface(input)
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
          }
        } catch (e: IOException) {
          Log.w(TAG, "Failed to read EXIF orientation", e)
          ExifInterface.ORIENTATION_NORMAL
        }
    val matrix = Matrix()
    when (orientation) {
      ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
      ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
      ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
      ExifInterface.ORIENTATION_TRANSPOSE -> {
        matrix.postRotate(90f)
        matrix.postScale(-1f, 1f)
      }
      ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
      ExifInterface.ORIENTATION_TRANSVERSE -> {
        matrix.postRotate(270f)
        matrix.postScale(-1f, 1f)
      }
      ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
    }
    return matrix
  }

  // MARK: - Unregistration

  /**
   * Ends the session once the app is no longer registered. Unregistering does not stop a live
   * [DeviceSession] — the SDK leaves that to the app — and this view model is scoped to the
   * activity rather than the camera screen, so nothing else would tear the session down before the
   * next registration brought the screen back mid-stream.
   *
   * Stopping is enough on its own: it closes the attached capabilities, and the resulting terminal
   * session and stream states drive the existing collectors through [onStreamTerminated] and
   * [cleanupSession].
   */
  private fun handleUnregistered() {
    session?.stop()
  }

  override fun onCleared() {
    super.onCleared()
    clearStreamResources()
    session?.stop()
    cleanupSession()
    audioInputHandler.cleanup()
    videoRecorder.close()
    recorderChannel.close()
    rawFrames.close()
    detector?.close()
    roiDetector?.close()
    handTracker?.close()
    frameCsv?.flush()
  }

  class Factory(
      private val application: Application,
      private val wearablesViewModel: WearablesViewModel,
  ) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      if (modelClass.isAssignableFrom(CameraViewModel::class.java)) {
        @Suppress("UNCHECKED_CAST")
        return CameraViewModel(application, wearablesViewModel) as T
      }
      throw IllegalArgumentException("Unknown ViewModel class")
    }
  }
}
