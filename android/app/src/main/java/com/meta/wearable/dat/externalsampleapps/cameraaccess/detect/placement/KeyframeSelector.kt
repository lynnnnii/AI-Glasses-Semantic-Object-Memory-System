// KeyframeSelector - 내려놓음이 확정되면 그 전후 프레임 중 물체와 주변이 가장 잘 보이는 1장을 고른다.
//
// - 최근 bufferMs(3초) 프레임을 링 버퍼에 둔다. 디코더가 프레임마다 새 I420 배열을 만들어 주므로 복사 없이 참조만 보관한다.
//   (504x896 I420 = 약 0.68 MB, 7.4 fps × 3초 ≈ 22장 ≈ 15 MB)
// - 확정 시점에는 버퍼에 "과거" 프레임만 있다. 손을 뗀 직후는 손이 물체를 가리는 경우가 많으므로
//   확정 뒤 afterMs(1초) 동안 들어오는 프레임도 후보로 더 모은 다음 고른다.
//   놓고 바로 고개를 돌린 경우는 과거 버퍼의 프레임에서 고르게 된다.
// - 후보: 놓은 시각 이후, 그 물체가 보이는 프레임만. 유효 후보가 없으면 저장하지 않는다.
//
// 점수 (모두 0~1, 가중합)
//   탐지 신뢰도 0.25 · 선명도 0.15 · 머리 움직임 적음 0.10 · 손 가림 적음 0.20 · 배치 안정성 0.20 · 주변 환경 0.10
//   선명도는 Detecting Snap Points (ECCV 2014)에서 흐림만으로도 "사진다운 프레임"을 꽤 고를 수 있었던 점을 참고했다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement

import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking.Bbox
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class KeyframeSelector(
    private val bufferMs: Long = 3000,
    private val afterMs: Long = 1000,
    /** 이보다 머리가 많이 움직인 프레임은 머리 움직임 점수 0 (기준 좌표 px/프레임) */
    private val headShiftMax: Float = 40f,
) {
  data class Weights(
      val confidence: Float = 0.25f,
      val sharpness: Float = 0.15f,
      val headStill: Float = 0.10f,
      val unoccluded: Float = 0.20f,
      val stability: Float = 0.20f,
      val context: Float = 0.10f,
  )

  /** 프레임 하나의 기록. 좌표는 기준 좌표(폭 504), [frameW]/[frameH]도 기준 좌표 크기 */
  class FrameRec(
      val timeMs: Long,
      val data: ByteArray,
      val width: Int,
      val height: Int,
      val frameW: Float,
      val frameH: Float,
      /** 물체 기억 번호 → (박스, 점수) */
      val objects: Map<Int, Pair<Bbox, Float>>,
      val handBoxes: List<Bbox>,
      val headShift: Float,
      val sharpness: Float,
  )

  data class Scores(
      val total: Float,
      val confidence: Float,
      val sharpness: Float,
      val headStill: Float,
      val unoccluded: Float,
      val stability: Float,
      val context: Float,
  )

  data class Selection(
      val event: PlacementDetector.Event,
      val frame: FrameRec,
      val scores: Scores,
      val candidateCount: Int,
  )

  /** 고를 프레임이 없었던 이벤트 */
  data class Miss(val event: PlacementDetector.Event, val reason: String)

  private class Pending(val event: PlacementDetector.Event, val deadline: Long) {
    val candidates = ArrayList<FrameRec>()
  }

  var weights = Weights()
  private val buffer = ArrayDeque<FrameRec>()
  private val pending = ArrayList<Pending>()

  /** 대표 프레임을 고르는 중인 이벤트가 있는지 (있으면 절전하지 않는다) */
  val busy: Boolean
    get() = pending.isNotEmpty()

  /** 지금 버퍼에 든 프레임 수 (화면 표시용) */
  val bufferSize: Int
    get() = buffer.size

  fun reset() {
    buffer.clear()
    pending.clear()
  }

  /** 확정 이벤트가 나면 호출. 과거 버퍼에서 놓은 시각 이후 프레임을 후보로 담는다. */
  fun onPlaced(e: PlacementDetector.Event, nowMs: Long) {
    val p = Pending(e, nowMs + afterMs)
    for (f in buffer) if (f.timeMs >= e.releaseMs) p.candidates += f
    pending += p
  }

  /**
   * 매 프레임 호출. 버퍼에 넣고, 수집 중인 이벤트에 후보로 더한 뒤, 마감된 이벤트의 결과를 돌려준다.
   */
  fun addFrame(f: FrameRec): Pair<List<Selection>, List<Miss>> {
    buffer.addLast(f)
    while (buffer.isNotEmpty() && f.timeMs - buffer.first().timeMs > bufferMs) buffer.removeFirst()
    for (p in pending) p.candidates += f

    val done = pending.filter { f.timeMs >= it.deadline }
    pending.removeAll(done)
    val picks = ArrayList<Selection>()
    val misses = ArrayList<Miss>()
    for (p in done) {
      val sel = select(p.event, p.candidates)
      if (sel != null) picks += sel else misses += Miss(p.event, "물체가 보이는 후보 프레임 없음")
    }
    return picks to misses
  }

  fun select(e: PlacementDetector.Event, candidates: List<FrameRec>): Selection? {
    val valid = candidates.filter { it.objects.containsKey(e.key) && it.timeMs >= e.releaseMs }
    if (valid.isEmpty()) return null
    val maxSharp = valid.maxOf { it.sharpness }.coerceAtLeast(1e-6f)
    var best: Selection? = null
    for (f in valid) {
      val s = score(e, f, maxSharp)
      if (best == null || s.total > best.scores.total) best = Selection(e, f, s, valid.size)
    }
    return best
  }

  fun score(e: PlacementDetector.Event, f: FrameRec, maxSharp: Float): Scores {
    val (box, conf) = f.objects.getValue(e.key)
    val w = weights
    val confidence = (conf / 0.6f).coerceIn(0f, 1f)
    val sharp = (f.sharpness / maxSharp).coerceIn(0f, 1f)
    val head = 1f - (f.headShift / headShiftMax).coerceIn(0f, 1f)
    val unocc = 1f - coverage(box, f.handBoxes)
    // 놓은 직후(0.3초 안)는 손이 아직 가까이 있어 덜 안정적인 장면으로 본다
    val stable = if (f.timeMs - e.releaseMs >= 300) 1f else 0.5f
    val context = contextScore(box, f.frameW, f.frameH)
    val total =
        w.confidence * confidence +
            w.sharpness * sharp +
            w.headStill * head +
            w.unoccluded * unocc +
            w.stability * stable +
            w.context * context
    return Scores(total, confidence, sharp, head, unocc, stable, context)
  }

  companion object {
    /** 물체 박스 중 손 박스에 덮인 비율 (0~1, 손 여러 개면 합을 1로 자름) */
    fun coverage(b: Bbox, hands: List<Bbox>): Float {
      val area = (b.right - b.left) * (b.bottom - b.top)
      if (area <= 0f) return 1f
      var inter = 0f
      for (h in hands) {
        val ix = max(0f, min(b.right, h.right) - max(b.left, h.left))
        val iy = max(0f, min(b.bottom, h.bottom) - max(b.top, h.top))
        inter += ix * iy
      }
      return (inter / area).coerceIn(0f, 1f)
    }

    /** 물체가 화면 가장자리에 잘리지 않고, 너무 작거나 크지 않으면(주변이 함께 보임) 높게 */
    fun contextScore(b: Bbox, fw: Float, fh: Float): Float {
      val m = 0.02f
      val inside = b.left > fw * m && b.top > fh * m && b.right < fw * (1 - m) && b.bottom < fh * (1 - m)
      val frac = (b.right - b.left) * (b.bottom - b.top) / (fw * fh)
      val sizeOk = frac in 0.005f..0.25f
      return (if (inside) 1f else 0.4f) * (if (sizeOk) 1f else 0.6f)
    }

    /**
     * I420의 Y 평면으로 선명도(라플라시안 분산)를 구한다. 2픽셀 간격으로만 읽어 약 1 ms.
     * 흐린 프레임(움직임 번짐)일수록 작다.
     */
    fun sharpness(y: ByteArray, w: Int, h: Int): Float {
      var sum = 0.0
      var sq = 0.0
      var n = 0
      var yy = 2
      while (yy < h - 2) {
        val r = yy * w
        var xx = 2
        while (xx < w - 2) {
          val c = y[r + xx].toInt() and 0xFF
          val lap =
              (y[r + xx - 2].toInt() and 0xFF) + (y[r + xx + 2].toInt() and 0xFF) +
                  (y[r - 2 * w + xx].toInt() and 0xFF) + (y[r + 2 * w + xx].toInt() and 0xFF) - 4 * c
          sum += lap
          sq += lap.toDouble() * lap
          n++
          xx += 2
        }
        yy += 2
      }
      if (n == 0) return 0f
      val mean = sum / n
      return (sq / n - mean * mean).toFloat()
    }

    fun shiftMagnitude(dx: Float, dy: Float) = hypot(dx, dy)
  }
}
