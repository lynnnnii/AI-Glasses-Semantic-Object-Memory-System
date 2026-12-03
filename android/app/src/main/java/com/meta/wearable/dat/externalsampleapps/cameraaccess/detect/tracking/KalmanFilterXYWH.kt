// KalmanFilterXYWH - BoT-SORT가 쓰는 칼만 필터 (ultralytics trackers/utils/kalman_filter.py의 KalmanFilterXYWH를 옮김).
//
// 상태 8개: [cx, cy, w, h, vx, vy, vw, vh]  (박스 중심, 너비, 높이와 각각의 프레임당 속도)
// 관측 4개: [cx, cy, w, h]
// 등속 운동 모델이고, 잡음 크기는 박스 크기에 비례한다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.tracking

class KalmanFilterXYWH {
  companion object {
    private const val STD_POS = 1.0 / 20
    private const val STD_VEL = 1.0 / 160
    private const val N = 8
  }

  class State(val mean: DoubleArray, val cov: Array<DoubleArray>)

  fun initiate(z: DoubleArray): State {
    val mean = DoubleArray(N).also { for (i in 0 until 4) it[i] = z[i] }
    val w = z[2]
    val h = z[3]
    val std =
        doubleArrayOf(
            2 * STD_POS * w, 2 * STD_POS * h, 2 * STD_POS * w, 2 * STD_POS * h,
            10 * STD_VEL * w, 10 * STD_VEL * h, 10 * STD_VEL * w, 10 * STD_VEL * h,
        )
    val cov = Array(N) { i -> DoubleArray(N).also { it[i] = std[i] * std[i] } }
    return State(mean, cov)
  }

  /** 한 프레임 앞으로 예측 (제자리에서 갱신). */
  fun predict(s: State) {
    val m = s.mean
    val w = m[2]
    val h = m[3]
    val q =
        doubleArrayOf(
            STD_POS * w, STD_POS * h, STD_POS * w, STD_POS * h,
            STD_VEL * w, STD_VEL * h, STD_VEL * w, STD_VEL * h,
        )
    // mean = F·mean  (F = I + 위치←속도)
    for (i in 0 until 4) m[i] += m[i + 4]
    // cov = F·P·Fᵀ + Q
    val p = s.cov
    val fp = Array(N) { i -> DoubleArray(N) { j -> p[i][j] + if (i < 4) p[i + 4][j] else 0.0 } }
    for (i in 0 until N) {
      for (j in 0 until N) {
        p[i][j] = fp[i][j] + (if (j < 4) fp[i][j + 4] else 0.0) + if (i == j) q[i] * q[i] else 0.0
      }
    }
  }

  /** 관측 z = [cx, cy, w, h]로 보정 (제자리에서 갱신). */
  fun update(s: State, z: DoubleArray) {
    val m = s.mean
    val p = s.cov
    val w = m[2]
    val h = m[3]
    val r = doubleArrayOf(STD_POS * w, STD_POS * h, STD_POS * w, STD_POS * h)
    // S = H·P·Hᵀ + R  (4x4)
    val sMat = Array(4) { i -> DoubleArray(4) { j -> p[i][j] + if (i == j) r[i] * r[i] else 0.0 } }
    val sInv = invert4(sMat) ?: return
    // K = P·Hᵀ·S⁻¹  (8x4)
    val k = Array(N) { i -> DoubleArray(4) { j -> (0 until 4).sumOf { t -> p[i][t] * sInv[t][j] } } }
    val y = DoubleArray(4) { z[it] - m[it] }
    for (i in 0 until N) m[i] += (0 until 4).sumOf { j -> k[i][j] * y[j] }
    // P = P - K·S·Kᵀ  (= P - K·H·P)
    val kh = Array(N) { i -> DoubleArray(N) { j -> (0 until 4).sumOf { t -> k[i][t] * p[t][j] } } }
    for (i in 0 until N) for (j in 0 until N) p[i][j] -= kh[i][j]
  }

  private fun invert4(a: Array<DoubleArray>): Array<DoubleArray>? {
    val n = 4
    val m = Array(n) { i -> DoubleArray(2 * n) { j -> if (j < n) a[i][j] else if (j - n == i) 1.0 else 0.0 } }
    for (c in 0 until n) {
      var piv = c
      for (r in c + 1 until n) if (kotlin.math.abs(m[r][c]) > kotlin.math.abs(m[piv][c])) piv = r
      if (kotlin.math.abs(m[piv][c]) < 1e-12) return null
      val tmp = m[c]
      m[c] = m[piv]
      m[piv] = tmp
      val d = m[c][c]
      for (j in 0 until 2 * n) m[c][j] /= d
      for (r in 0 until n) {
        if (r == c) continue
        val f = m[r][c]
        if (f != 0.0) for (j in 0 until 2 * n) m[r][j] -= f * m[c][j]
      }
    }
    return Array(n) { i -> DoubleArray(n) { j -> m[i][j + n] } }
  }
}
