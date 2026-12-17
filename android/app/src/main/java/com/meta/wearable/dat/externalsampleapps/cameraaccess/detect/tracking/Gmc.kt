// Gmc - 카메라 움직임 보정 (Global Motion Compensation).
//
// 안경은 머리에 달려 있어서 고개만 돌려도 화면 속 물체가 크게 움직인다. 칼만 필터는 이걸 "물체가 움직였다"로
// 착각하므로, 프레임 사이에 화면 전체가 얼마나 밀렸는지 구해 트랙 위치를 같이 옮겨 준다.
//
// ultralytics BoT-SORT는 OpenCV 광학 흐름으로 아핀 변환(회전·확대 포함)을 구하지만, 앱에 OpenCV를 넣지 않기 위해
// 여기선 평행 이동(dx, dy)만 구한다. 밝기(Y) 평면을 64px 폭으로 줄인 뒤, 32px에서 넓게 찾고 64px에서 다듬는다.
// 고개를 좌우·상하로 돌리는 움직임은 화면에서 대부분 평행 이동으로 보이므로 이것만으로도 효과가 크다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking

import kotlin.math.abs

class Gmc(private val thumbWidth: Int = 64) {
  companion object {
    /** 거친 단계 탐색 범위 (32px 폭 기준 ±8px = 화면 폭의 ±25%) */
    private const val COARSE_RANGE = 8
    private const val FINE_RANGE = 2
    /** (0,0)보다 이만큼은 더 잘 맞아야 이동으로 인정 (무늬 없는 화면에서 엉뚱한 값 방지) */
    private const val MIN_GAIN = 0.05f
  }

  private var prev: IntArray? = null
  private var prevSmall: IntArray? = null
  private var tw = 0
  private var th = 0
  private var srcW = 0
  private var srcH = 0

  /** 마지막으로 구한 이동량 (원본 픽셀 단위). 화면 표시·로그용 */
  var lastShiftX = 0f
    private set
  var lastShiftY = 0f
    private set

  /**
   * I420/YUV의 Y 평면(앞쪽 w*h 바이트)으로 이전 프레임 대비 화면 내용의 이동량을 구한다.
   * 반환: [dx, dy] (원본 픽셀). 첫 프레임이거나 크기가 바뀌면 [0, 0].
   */
  fun estimate(yuv: ByteArray, w: Int, h: Int): FloatArray {
    val newTh = (h.toLong() * thumbWidth / w).toInt()
    val cur = downsample(yuv, w, h, thumbWidth, newTh)
    val curSmall = half(cur, thumbWidth, newTh)
    val p = prev
    val ps = prevSmall
    val sizeChanged = w != srcW || h != srcH
    prev = cur
    prevSmall = curSmall
    srcW = w
    srcH = h
    tw = thumbWidth
    th = newTh
    if (p == null || ps == null || sizeChanged) return zero()

    // 1) 거친 단계 (32px 폭)
    val sw = tw / 2
    val sh = th / 2
    var best = sad(ps, curSmall, sw, sh, 0, 0)
    val base = best
    var bx = 0
    var by = 0
    for (dy in -COARSE_RANGE..COARSE_RANGE) {
      for (dx in -COARSE_RANGE..COARSE_RANGE) {
        val s = sad(ps, curSmall, sw, sh, dx, dy)
        if (s < best) {
          best = s
          bx = dx
          by = dy
        }
      }
    }
    // 2) 고운 단계 (64px 폭)
    var fbest = Float.MAX_VALUE
    var fx = 2 * bx
    var fy = 2 * by
    val cx = fx
    val cy = fy
    for (dy in cy - FINE_RANGE..cy + FINE_RANGE) {
      for (dx in cx - FINE_RANGE..cx + FINE_RANGE) {
        val s = sad(p, cur, tw, th, dx, dy)
        if (s < fbest) {
          fbest = s
          fx = dx
          fy = dy
        }
      }
    }
    val zeroFine = sad(p, cur, tw, th, 0, 0)
    if (base <= 0f || fbest > zeroFine * (1 - MIN_GAIN)) return zero()

    lastShiftX = fx * w.toFloat() / tw
    lastShiftY = fy * h.toFloat() / th
    return floatArrayOf(lastShiftX, lastShiftY)
  }

  fun reset() {
    prev = null
    prevSmall = null
  }

  private fun zero(): FloatArray {
    lastShiftX = 0f
    lastShiftY = 0f
    return floatArrayOf(0f, 0f)
  }

  /** 블록 평균으로 축소 */
  private fun downsample(y: ByteArray, w: Int, h: Int, ow: Int, oh: Int): IntArray {
    val out = IntArray(ow * oh)
    for (ty in 0 until oh) {
      val y0 = ty * h / oh
      val y1 = maxOf(y0 + 1, (ty + 1) * h / oh)
      for (tx in 0 until ow) {
        val x0 = tx * w / ow
        val x1 = maxOf(x0 + 1, (tx + 1) * w / ow)
        var sum = 0
        // 블록 안을 2픽셀 간격으로만 읽어 속도를 아낀다
        var cnt = 0
        var yy = y0
        while (yy < y1) {
          val row = yy * w
          var xx = x0
          while (xx < x1) {
            sum += y[row + xx].toInt() and 0xFF
            cnt++
            xx += 2
          }
          yy += 2
        }
        out[ty * ow + tx] = sum / maxOf(cnt, 1)
      }
    }
    return out
  }

  private fun half(a: IntArray, w: Int, h: Int): IntArray {
    val ow = w / 2
    val oh = h / 2
    return IntArray(ow * oh) { i ->
      val x = (i % ow) * 2
      val y = (i / ow) * 2
      (a[y * w + x] + a[y * w + x + 1] + a[(y + 1) * w + x] + a[(y + 1) * w + x + 1]) / 4
    }
  }

  /**
   * cur(x+dx, y+dy) ≈ prev(x, y) 인 정도 (겹치는 영역의 평균 절대 차이).
   * 겹치는 영역이 절반 미만이면 매우 큰 값.
   */
  private fun sad(prev: IntArray, cur: IntArray, w: Int, h: Int, dx: Int, dy: Int): Float {
    val x0 = maxOf(0, -dx)
    val x1 = minOf(w, w - dx)
    val y0 = maxOf(0, -dy)
    val y1 = minOf(h, h - dy)
    val area = (x1 - x0) * (y1 - y0)
    if (x1 <= x0 || y1 <= y0 || area * 2 < w * h) return Float.MAX_VALUE
    var sum = 0L
    for (y in y0 until y1) {
      val pr = y * w
      val cr = (y + dy) * w + dx
      for (x in x0 until x1) sum += abs(prev[pr + x] - cur[cr + x])
    }
    return sum.toFloat() / area
  }
}
