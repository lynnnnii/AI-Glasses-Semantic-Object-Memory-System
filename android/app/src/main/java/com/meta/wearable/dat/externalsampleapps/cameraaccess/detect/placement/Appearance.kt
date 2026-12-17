// Appearance - YOLO 내부 특징으로 물체 외형 벡터를 만든다.
//
// best.onnx에 탐지 헤드로 들어가는 넥 특징 두 개를 추가 출력으로 꺼내 두었다 (output0 결과는 그대로).
//   feat_p3 [1, 64, 80, 80]  (640 입력 기준 8px 간격)  - 무늬·질감처럼 세밀한 외형
//   feat_p4 [1, 128, 40, 40] (16px 간격)               - 모양처럼 조금 넓은 외형
// 직사각형 입력 모델(예: 384x672)이면 특징 맵도 직사각형이다 (P3 48x84, P4 24x42). 간격(8px, 16px)은 같다.
// 물체 박스 안쪽(가장자리 10%는 배경이 섞이므로 뺌)을 평균 내고, 각각 길이 1로 맞춘 뒤 이어 붙여 192차원 벡터를 만든다.
// 두 벡터의 코사인 유사도(내적)로 "같은 물체인지"를 본다.
//
// ultralytics BoT-SORT도 별도 ReID 모델 대신 탐지 모델의 특징을 그대로 쓰는 방식("model: auto")을 제공한다.
// 별도 모델이 없어 추가 추론 시간이 들지 않는 대신, 탐지용으로 학습된 특징이라 같은 종류·비슷한 생김새의 물체
// (예: 검은 폰 두 대)는 구분이 약할 수 있다. 정밀한 재식별은 서버에서 한다.
//
// 안드로이드 의존이 없어 PC 단위 테스트가 가능하다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

object Appearance {
  const val P3_C = 64
  const val P3_S = 80
  const val P4_C = 128
  const val P4_S = 40
  const val DIM = P3_C + P4_C

  /**
   * [x1]~[y2]: 640 입력(레터박스) 좌표의 박스.
   * 반환: 길이 1인 192차원 벡터. 박스가 너무 작으면 가장 가까운 칸 하나를 쓴다.
   */
  fun embed(
      p3: FloatArray,
      p4: FloatArray,
      x1: Float,
      y1: Float,
      x2: Float,
      y2: Float,
      /** P3 특징 맵 가로·세로 칸 수 (P4는 그 절반) */
      p3w: Int = P3_S,
      p3h: Int = P3_S,
  ): FloatArray {
    // 가장자리 10%를 뺀 안쪽 영역
    val mx = (x2 - x1) * 0.1f
    val my = (y2 - y1) * 0.1f
    val a = pool(p3, P3_C, p3w, p3h, 8f, x1 + mx, y1 + my, x2 - mx, y2 - my)
    val b = pool(p4, P4_C, p3w / 2, p3h / 2, 16f, x1 + mx, y1 + my, x2 - mx, y2 - my)
    normalize(a)
    normalize(b)
    val out = FloatArray(DIM)
    val k = (1.0 / sqrt(2.0)).toFloat()
    for (i in a.indices) out[i] = a[i] * k
    for (i in b.indices) out[P3_C + i] = b[i] * k
    return out
  }

  /** 특징 맵 [c, sh, sw]에서 박스가 덮는 칸들의 채널별 평균 */
  fun pool(feat: FloatArray, c: Int, sw: Int, sh: Int, stride: Float, x1: Float, y1: Float, x2: Float, y2: Float): FloatArray {
    var gx0 = floor(x1 / stride).toInt().coerceIn(0, sw - 1)
    var gy0 = floor(y1 / stride).toInt().coerceIn(0, sh - 1)
    var gx1 = (ceil(x2 / stride).toInt() - 1).coerceIn(0, sw - 1)
    var gy1 = (ceil(y2 / stride).toInt() - 1).coerceIn(0, sh - 1)
    if (gx1 < gx0) {
      gx0 = ((x1 + x2) / 2 / stride).toInt().coerceIn(0, sw - 1)
      gx1 = gx0
    }
    if (gy1 < gy0) {
      gy0 = ((y1 + y2) / 2 / stride).toInt().coerceIn(0, sh - 1)
      gy1 = gy0
    }
    val n = (gx1 - gx0 + 1) * (gy1 - gy0 + 1)
    val out = FloatArray(c)
    val plane = sw * sh
    for (ch in 0 until c) {
      var sum = 0f
      val base = ch * plane
      for (gy in gy0..gy1) {
        val row = base + gy * sw
        for (gx in gx0..gx1) sum += feat[row + gx]
      }
      out[ch] = sum / n
    }
    return out
  }

  fun normalize(v: FloatArray) {
    var sq = 0f
    for (x in v) sq += x * x
    val n = sqrt(sq)
    if (n > 1e-6f) for (i in v.indices) v[i] /= n
  }

  /** 두 외형 벡터의 유사도 (길이 1 벡터의 내적, -1~1) */
  fun similarity(a: FloatArray, b: FloatArray): Float {
    var d = 0f
    for (i in 0 until minOf(a.size, b.size)) d += a[i] * b[i]
    return d
  }
}
