// YoloDetector - 파인튜닝한 YOLO26n(ONNX, end2end)을 공기계에서 돌린다.
//
// 모델: assets/best.onnx (v1, 640x640) 또는 v2 모델 (tools/export_v2.py)
//   입력  images  [1, 3, H, W]      RGB, 0~1, 레터박스(회색 114 패딩). H, W는 모델에서 읽는다
//         v2 best_rect.onnx는 672x384 세로 직사각형이라 안경 영상(504x896)이 여백 거의 없이 들어간다
//   출력  output0 [1, 300, 6]       x1, y1, x2, y2, score, class (입력 좌표, NMS 불필요)
//         feat_p3 [1, 64, H/8, W/8], feat_p4 [1, 128, H/16, W/16]  탐지 헤드 입력 특징 (외형 벡터용, 선택)
// 클래스 이름은 ONNX 메타데이터("names")에서 읽는다.
// [ep]: 실행 방식 "cpu" / "xnnpack" / "nnapi" (폰에서 재 보고 가장 빠른 것을 쓴다).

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

class YoloDetector(
    context: Context,
    modelAsset: String = "best.onnx",
    val ep: String = "cpu",
    threads: Int = 4,
) : AutoCloseable {
  companion object {
    private const val PAD = 114f / 255f
    private const val NMS_IOU = 0.7f
    /** 손 주변 확대 탐지 영역의 최대 한 변 (px). 320 입력 모델에서 전체 화면 탐지보다 1.5배 이상 크게 보이게 */
    private const val REGION_MAX = 288f

    /** 손 박스를 중심으로 한 정사각형 확대 탐지 영역 (손 크기의 1.8배, 최대 REGION_MAX) */
    fun handRegion(hand: RectF): RectF {
      val side = minOf(maxOf(hand.width(), hand.height()) * 1.8f, REGION_MAX)
      return RectF(hand.centerX() - side / 2, hand.centerY() - side / 2, hand.centerX() + side / 2, hand.centerY() + side / 2)
    }

    /** 전체 화면 탐지에 확대 탐지를 합친다. 크게 겹치면(종류가 달라도) 점수가 높은 쪽 하나만, 안 겹치면 더한다 */
    fun merge(full: List<Detection>, extra: List<Detection>): List<Detection> {
      val out = full.toMutableList()
      for (d in extra) {
        val i = out.indexOfFirst { iou(it.box, d.box) > 0.5f }
        if (i < 0) out += d else if (d.score > out[i].score) out[i] = d
      }
      return out
    }

    fun iou(a: RectF, b: RectF): Float {
      val ix = maxOf(0f, minOf(a.right, b.right) - maxOf(a.left, b.left))
      val iy = maxOf(0f, minOf(a.bottom, b.bottom) - maxOf(a.top, b.top))
      val inter = ix * iy
      val union = a.width() * a.height() + b.width() * b.height() - inter
      return if (union <= 0f) 0f else inter / union
    }
  }

  private val env = OrtEnvironment.getEnvironment()
  private val session: OrtSession
  private val inputName: String
  val labels: List<String>
  /** 모델 입력 크기 (픽셀) */
  val inputW: Int
  val inputH: Int

  private val input: FloatBuffer
  private val pixels: IntArray

  // 전처리 속도: direct FloatBuffer에 값을 하나씩 put 하면 느리므로(프레임당 수십만 번),
  // 일반 FloatArray에 채운 뒤 한 번에 복사한다. 0~255 → 0~1 변환은 미리 만든 표를 쓴다.
  private val chw: FloatArray
  private val norm = FloatArray(256) { it / 255f }
  // 패딩(회색) 영역은 프레임 크기가 같으면 그대로이므로, 크기가 바뀔 때만 다시 채운다.
  private var lastNw = -1
  private var lastNh = -1

  // 외형 특징 (넥 출력 P3, P4). 매 프레임 덮어쓴다. 모델에 없으면 빈 배열
  private val p3w: Int
  private val p3h: Int
  private val p3: FloatArray
  private val p4: FloatArray
  private var hasFeatures = false
  private var lastR = 1f
  private var lastPadX = 0
  private var lastPadY = 0

  init {
    val bytes = context.assets.open(modelAsset).use { it.readBytes() }
    val options =
        OrtSession.SessionOptions().apply {
          setIntraOpNumThreads(threads)
          setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
          when (ep) {
            "xnnpack" -> addXnnpack(mapOf("intra_op_num_threads" to "4"))
            "nnapi" -> addNnapi()
          }
        }
    session = env.createSession(bytes, options)
    inputName = session.inputNames.first()
    labels = parseNames(session.metadata.customMetadata["names"])
    val shape = (session.inputInfo.getValue(inputName).info as ai.onnxruntime.TensorInfo).shape // [1, 3, H, W]
    inputH = shape[2].toInt()
    inputW = shape[3].toInt()
    input = ByteBuffer.allocateDirect(4 * 3 * inputW * inputH).order(ByteOrder.nativeOrder()).asFloatBuffer()
    pixels = IntArray(inputW * inputH)
    chw = FloatArray(3 * inputW * inputH)
    val f3 = session.outputInfo["feat_p3"]?.let { (it.info as ai.onnxruntime.TensorInfo).shape } // [1, 64, H/8, W/8]
    p3h = f3?.get(2)?.toInt() ?: 0
    p3w = f3?.get(3)?.toInt() ?: 0
    p3 = FloatArray(Appearance.P3_C * p3w * p3h)
    p4 = FloatArray(Appearance.P4_C * (p3w / 2) * (p3h / 2))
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

    // 레터박스: 비율을 유지해 입력 크기 안에 넣고 남는 곳은 회색으로 채운다.
    val w = bitmap.width
    val h = bitmap.height
    val r = minOf(inputW.toFloat() / w, inputH.toFloat() / h)
    val nw = Math.round(w * r)
    val nh = Math.round(h * r)
    val padX = (inputW - nw) / 2
    val padY = (inputH - nh) / 2
    val scaled = if (nw == w && nh == h) bitmap else Bitmap.createScaledBitmap(bitmap, nw, nh, true)
    scaled.getPixels(pixels, 0, nw, 0, 0, nw, nh)
    if (scaled !== bitmap) scaled.recycle()

    val plane = inputW * inputH
    if (nw != lastNw || nh != lastNh) {
      chw.fill(PAD)
      lastNw = nw
      lastNh = nh
    }
    val g0 = plane
    val b0 = 2 * plane
    for (y in 0 until nh) {
      val row = (y + padY) * inputW + padX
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
            longArrayOf(1, 3, inputH.toLong(), inputW.toLong()),
        )
        .use { tensor ->
          session.run(mapOf(inputName to tensor)).use { out ->
            t2 = SystemClock.elapsedRealtimeNanos()
            // 외형 특징 (모델에 추가 출력이 있을 때만). 다음 프레임 전까지 embed()에서 쓴다.
            val f3 = out.get("feat_p3").orElse(null) as? OnnxTensor
            val f4 = out.get("feat_p4").orElse(null) as? OnnxTensor
            if (f3 != null && f4 != null && p3.isNotEmpty()) {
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
        p3w,
        p3h,
    )
  }

  /** [bitmap]에서 [regions](픽셀 좌표)를 잘라 각각 탐지하고 박스를 원래 좌표로 되돌린다 (손 주변 확대 탐지) */
  fun detectRegions(bitmap: Bitmap, regions: List<RectF>, confidence: Float): List<Detection> {
    val out = ArrayList<Detection>()
    for (r in regions) {
      val x0 = r.left.toInt().coerceIn(0, bitmap.width - 1)
      val y0 = r.top.toInt().coerceIn(0, bitmap.height - 1)
      val x1 = r.right.toInt().coerceIn(x0 + 1, bitmap.width)
      val y1 = r.bottom.toInt().coerceIn(y0 + 1, bitmap.height)
      if (x1 - x0 < 32 || y1 - y0 < 32) continue
      val crop = Bitmap.createBitmap(bitmap, x0, y0, x1 - x0, y1 - y0)
      try {
        for (d in detect(crop, confidence).detections) {
          // 잘린 가장자리에 걸린 박스는 물건의 일부만 본 것이라 버린다 (전체 화면 탐지가 맡는다)
          val e = 2f
          if ((x0 > 0 && d.box.left < e) || (y0 > 0 && d.box.top < e) ||
              (x1 < bitmap.width && d.box.right > crop.width - e) || (y1 < bitmap.height && d.box.bottom > crop.height - e)) continue
          out += d.copy(box = RectF(d.box.left + x0, d.box.top + y0, d.box.right + x0, d.box.bottom + y0))
        }
      } finally {
        crop.recycle()
      }
    }
    return out
  }

  @Synchronized
  override fun close() {
    session.close()
  }
}
