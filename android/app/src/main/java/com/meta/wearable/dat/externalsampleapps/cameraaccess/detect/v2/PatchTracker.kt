// PatchTracker - 놓인 물건이 YOLO에 안 잡혀도 그 자리에 그대로 있는지 밝기(Y) 패치로 확인한다.
//
// 지갑처럼 납작한 물건은 내려놓고 나면 탐지가 자주 끊긴다 (v1에서는 그래서 UNCERTAIN으로 끝나 사진 없이 놓쳤다).
// 손이 닿지 않은 채 보이는 프레임마다 물건 박스 안쪽(가장자리 15% 뺌)을 16x16 칸으로 나눠 칸마다 평균 밝기를 떠 두고(remember),
// 안 보이는 프레임에는 머리 움직임으로 예측한 자리 주변(안쪽 박스 크기의 ±50%)을 옮겨 가며
// 정규화 상호상관(NCC)이 가장 높은 곳을 찾는다(find).
// 칸 평균은 적분 영상으로 구해서 1px 간격으로 찾아도 빠르다 (찾는 자리가 아무리 많아도 최대 33x33곳).
// 칸 평균을 쓰므로 칸보다 작은 어긋남·잡음에 강하다. 무늬가 거의 없는 패치(단색)는 아무 데나 맞으므로 기억하지 않는다.
// 좌표는 모두 프레임 픽셀 좌표. 안드로이드 의존이 없어 PC 단위 테스트가 가능하다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.v2

import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking.Bbox
import kotlin.math.floor
import kotlin.math.sqrt

class PatchTracker(
    /** 이 값 이상이어야 같은 패치로 본다 (NCC, -1~1) */
    private val minScore: Float = 0.75f,
    /** 칸 평균의 표준편차(밝기 0~255)가 이보다 작은 패치는 무늬가 없어 기억하지 않는다 */
    private val minStd: Float = 4f,
) {
  private val tpls = HashMap<Int, FloatArray>()

  /** [y]: I420의 Y 평면 (폭 [w], 높이 [h]). 물건 [key]의 지금 모습을 기억한다. 무늬가 없거나 화면 밖이면 false */
  fun remember(key: Int, y: ByteArray, w: Int, h: Int, box: Bbox): Boolean {
    val b = inner(box)
    val ii = Integral(y, w, h, floor(b.left).toInt(), floor(b.top).toInt(), b.right.toInt() + 1, b.bottom.toInt() + 1)
    val v = cells(ii, b.left, b.top, (b.right - b.left) / N, (b.bottom - b.top) / N) ?: return false
    if (!normalize(v)) return false
    tpls[key] = v
    return true
  }

  fun forget(key: Int) {
    tpls.remove(key)
  }

  fun has(key: Int) = key in tpls

  /** 예상 박스 [predicted] 주변에서 물건 [key]를 찾는다. 찾으면 옮긴 박스, 못 찾으면 null */
  fun find(key: Int, y: ByteArray, w: Int, h: Int, predicted: Bbox, searchRatio: Float = 0.5f): Bbox? {
    val t = tpls[key] ?: return null
    val b = inner(predicted)
    val bw = b.right - b.left
    val bh = b.bottom - b.top
    val cw = bw / N
    val ch = bh / N
    if (cw < 1f || ch < 1f) return null
    val rx = (bw * searchRatio).toInt()
    val ry = (bh * searchRatio).toInt()
    val ii = Integral(y, w, h, floor(b.left).toInt() - rx, floor(b.top).toInt() - ry, b.right.toInt() + rx + 1, b.bottom.toInt() + ry + 1)
    val stepX = maxOf(1, rx / 16)
    val stepY = maxOf(1, ry / 16)
    var best = -2f
    var bx = 0
    var by = 0
    var dy = -ry
    while (dy <= ry) {
      var dx = -rx
      while (dx <= rx) {
        val v = cells(ii, b.left + dx, b.top + dy, cw, ch)
        if (v != null && normalize(v)) {
          var s = 0f
          for (i in v.indices) s += v[i] * t[i]
          if (s > best) {
            best = s
            bx = dx
            by = dy
          }
        }
        dx += stepX
      }
      dy += stepY
    }
    if (best < minScore) return null
    return Bbox(predicted.left + bx, predicted.top + by, predicted.right + bx, predicted.bottom + by)
  }

  private fun inner(b: Bbox): Bbox {
    val mx = (b.right - b.left) * 0.15f
    val my = (b.bottom - b.top) * 0.15f
    return Bbox(b.left + mx, b.top + my, b.right - mx, b.bottom - my)
  }

  /** (left, top)에서 시작하는 N×N 칸(칸 크기 cw×ch)의 평균 밝기. 적분 영상 범위를 벗어나면 null */
  private fun cells(ii: Integral, left: Float, top: Float, cw: Float, ch: Float): FloatArray? {
    val out = FloatArray(N * N)
    for (j in 0 until N) {
      val y0 = (top + j * ch).toInt()
      val y1 = maxOf(y0 + 1, (top + (j + 1) * ch).toInt())
      for (i in 0 until N) {
        val x0 = (left + i * cw).toInt()
        val x1 = maxOf(x0 + 1, (left + (i + 1) * cw).toInt())
        out[j * N + i] = ii.mean(x0, y0, x1, y1) ?: return null
      }
    }
    return out
  }

  /** 평균 0, 길이 1로 바꾼다. 무늬가 너무 적으면 false */
  private fun normalize(v: FloatArray): Boolean {
    val mean = v.average().toFloat()
    var sq = 0f
    for (i in v.indices) {
      v[i] -= mean
      sq += v[i] * v[i]
    }
    if (sqrt(sq / v.size) < minStd) return false
    val n = sqrt(sq)
    for (i in v.indices) v[i] /= n
    return true
  }

  /** Y 평면의 [x0, x1) × [y0, y1) 영역(화면 안으로 잘라냄) 적분 영상 */
  private class Integral(y: ByteArray, w: Int, h: Int, x0: Int, y0: Int, x1: Int, y1: Int) {
    val ox = x0.coerceIn(0, w)
    val oy = y0.coerceIn(0, h)
    val sw = x1.coerceIn(0, w) - ox
    val sh = y1.coerceIn(0, h) - oy
    private val sum = IntArray((sw + 1) * maxOf(0, sh + 1))

    init {
      for (j in 0 until sh) {
        var row = 0
        val src = (oy + j) * w + ox
        val dst = (j + 1) * (sw + 1)
        val up = j * (sw + 1)
        for (i in 0 until sw) {
          row += y[src + i].toInt() and 0xFF
          sum[dst + i + 1] = sum[up + i + 1] + row
        }
      }
    }

    /** 화면 좌표 [x0, x1) × [y0, y1)의 평균. 범위 밖이면 null */
    fun mean(x0: Int, y0: Int, x1: Int, y1: Int): Float? {
      val a = x0 - ox
      val b = y0 - oy
      val c = x1 - ox
      val d = y1 - oy
      if (a < 0 || b < 0 || c > sw || d > sh || c <= a || d <= b) return null
      val s = sum[d * (sw + 1) + c] - sum[b * (sw + 1) + c] - sum[d * (sw + 1) + a] + sum[b * (sw + 1) + a]
      return s.toFloat() / ((c - a) * (d - b))
    }
  }

  companion object {
    private const val N = 16
  }
}
