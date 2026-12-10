// YoloDetector - 파인튜닝한 YOLO26n(ONNX, end2end)을 공기계에서 돌린다.
//
// 모델: assets/best.onnx
//   입력  images  [1, 3, 640, 640]  RGB, 0~1, 레터박스(회색 114 패딩)
//   출력  output0 [1, 300, 6]       x1, y1, x2, y2, score, class (640 입력 좌표, NMS 불필요)
//         feat_p3 [1, 64, 80, 80], feat_p4 [1, 128, 40, 40]  탐지 헤드 입력 특징 (외형 벡터용, Appearance.kt)
// 클래스 이름은 ONNX 메타데이터("names")에서 읽는다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.Appearance
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

data class Detection(val classId: Int, val label: String, val score: Float, val box: RectF)

data class DetectionResult(
    val detections: List<Detection>,
    val preMs: Float,
    val inferenceMs: Float,
    val postMs: Float,
)

class YoloDetector(context: Context, modelAsset: String = "best.onnx") : AutoCloseable {
  companion object {
    const val INPUT_SIZE = 640
    private const val PAD = 114f / 255f
    private const val NMS_IOU = 0.7f
  }

  private val env = OrtEnvironment.getEnvironment()
  private val session: OrtSession
  private val inputName: String
  val labels: List<String>

  private val input: FloatBuffer =
      ByteBuffer.allocateDirect(4 * 3 * INPUT_SIZE * INPUT_SIZE)
          .order(ByteOrder.nativeOrder())
          .asFloatBuffer()
  private val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)

  // 전처리 속도: direct FloatBuffer에 값을 하나씩 put 하면 느리므로(프레임당 120만 번),
  // 일반 FloatArray에 채운 뒤 한 번에 복사한다. 0~255 → 0~1 변환은 미리 만든 표를 쓴다.
  private val chw = FloatArray(3 * INPUT_SIZE * INPUT_SIZE)
  private val norm = FloatArray(256) { it / 255f }
  // 패딩(회색) 영역은 프레임 크기가 같으면 그대로이므로, 크기가 바뀔 때만 다시 채운다.
  private var lastNw = -1
  private var lastNh = -1

  // 외형 특징 (넥 출력 P3, P4). 매 프레임 덮어쓴다.
  private val p3 = FloatArray(Appearance.P3_C * Appearance.P3_S * Appearance.P3_S)
  private val p4 = FloatArray(Appearance.P4_C * Appearance.P4_S * Appearance.P4_S)
  private var hasFeatures = false
  private var lastR = 1f
  private var lastPadX = 0
  private var lastPadY = 0

  init {
    val bytes = context.assets.open(modelAsset).use { it.readBytes() }
    val options =
        OrtSession.SessionOptions().apply {
          setIntraOpNumThreads(4)
          setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
    session = env.createSession(bytes, options)
    inputName = session.inputNames.first()
    labels = parseNames(session.metadata.customMetadata["names"])
  }

  /** "{0: 'smartphone', 1: 'wallet'}" -> [smartphone, wallet] */
  private fun parseNames(raw: String?): List<String> {
    if (raw == null) return emptyList()
    return Regex("""(\d+)\s*:\s*'([^']*)'""")
        .findAll(raw)
        .map { it.groupValues[1].toInt() to it.groupValues[2] }
        .sortedBy { it.first }
        .map { it.second }
        .toList()
  }

  @Synchronized
  fun detect(bitmap: Bitmap, confidence: Float): DetectionResult {
    val t0 = SystemClock.elapsedRealtimeNanos()

    // 레터박스: 비율을 유지해 640 안에 넣고 남는 곳은 회색으로 채운다.
    val w = bitmap.width
    val h = bitmap.height
    val r = minOf(INPUT_SIZE.toFloat() / w, INPUT_SIZE.toFloat() / h)
    val nw = Math.round(w * r)
    val nh = Math.round(h * r)
    val padX = (INPUT_SIZE - nw) / 2
    val padY = (INPUT_SIZE - nh) / 2
    val scaled = if (nw == w && nh == h) bitmap else Bitmap.createScaledBitmap(bitmap, nw, nh, true)
    scaled.getPixels(pixels, 0, nw, 0, 0, nw, nh)
    if (scaled !== bitmap) scaled.recycle()

    val plane = INPUT_SIZE * INPUT_SIZE
    if (nw != lastNw || nh != lastNh) {
      chw.fill(PAD)
      lastNw = nw
      lastNh = nh
    }
    val g0 = plane
    val b0 = 2 * plane
    for (y in 0 until nh) {
      val row = (y + padY) * INPUT_SIZE + padX
      val src = y * nw
      for (x in 0 until nw) {
        val p = pixels[src + x]
        val idx = row + x
        chw[idx] = norm[(p shr 16) and 0xFF]
        chw[g0 + idx] = norm[(p shr 8) and 0xFF]
        chw[b0 + idx] = norm[p and 0xFF]
      }
    }
    input.clear()
    input.put(chw)
    input.rewind()
    val t1 = SystemClock.elapsedRealtimeNanos()

    val detections = ArrayList<Detection>()
    var t2 = t1
    OnnxTensor.createTensor(
            env,
            input,
            longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong()),
        )
        .use { tensor ->
          session.run(mapOf(inputName to tensor)).use { out ->
            t2 = SystemClock.elapsedRealtimeNanos()
            // 외형 특징 (모델에 추가 출력이 있을 때만). 다음 프레임 전까지 embed()에서 쓴다.
            val f3 = out.get("feat_p3").orElse(null) as? OnnxTensor
            val f4 = out.get("feat_p4").orElse(null) as? OnnxTensor
            if (f3 != null && f4 != null) {
              f3.floatBuffer.get(p3)
              f4.floatBuffer.get(p4)
              hasFeatures = true
            } else {
              hasFeatures = false
            }
            lastR = r
            lastPadX = padX
            lastPadY = padY
            @Suppress("UNCHECKED_CAST") val rows = (out[0].value as Array<Array<FloatArray>>)[0]
            for (d in rows) {
              val score = d[4]
              if (score < confidence) continue
              val cls = d[5].toInt()
              val box =
                  RectF(
                      ((d[0] - padX) / r).coerceIn(0f, w.toFloat()),
                      ((d[1] - padY) / r).coerceIn(0f, h.toFloat()),
                      ((d[2] - padX) / r).coerceIn(0f, w.toFloat()),
                      ((d[3] - padY) / r).coerceIn(0f, h.toFloat()),
                  )
              detections += Detection(cls, labels.getOrElse(cls) { "class$cls" }, score, box)
            }
          }
        }
    detections.sortByDescending { it.score }
    // 같은 클래스에서 크게 겹치는 박스는 점수 높은 것만 남긴다 (end2end 모델이어도 가끔 중복 박스가 나옴)
    val kept = ArrayList<Detection>()
    for (d in detections) {
      if (kept.none { it.classId == d.classId && iou(it.box, d.box) > NMS_IOU }) kept += d
    }
    val t3 = SystemClock.elapsedRealtimeNanos()
    return DetectionResult(
        kept,
        preMs = (t1 - t0) / 1e6f,
        inferenceMs = (t2 - t1) / 1e6f,
        postMs = (t3 - t2) / 1e6f,
    )
  }

  /**
   * 마지막 detect()한 프레임에서 [box](그 비트맵의 픽셀 좌표) 영역의 외형 벡터 (192차원, 길이 1).
   * 모델에 특징 출력이 없으면 null.
   */
  @Synchronized
  fun embed(box: RectF): FloatArray? {
    if (!hasFeatures) return null
    return Appearance.embed(
        p3,
        p4,
        box.left * lastR + lastPadX,
        box.top * lastR + lastPadY,
        box.right * lastR + lastPadX,
        box.bottom * lastR + lastPadY,
    )
  }

  private fun iou(a: RectF, b: RectF): Float {
    val ix = maxOf(0f, minOf(a.right, b.right) - maxOf(a.left, b.left))
    val iy = maxOf(0f, minOf(a.bottom, b.bottom) - maxOf(a.top, b.top))
    val inter = ix * iy
    val union = a.width() * a.height() + b.width() * b.height() - inter
    return if (union <= 0f) 0f else inter / union
  }

  @Synchronized
  override fun close() {
    session.close()
  }
}
