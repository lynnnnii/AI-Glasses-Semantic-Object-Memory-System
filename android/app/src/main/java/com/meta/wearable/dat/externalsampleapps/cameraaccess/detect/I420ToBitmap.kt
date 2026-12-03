// I420ToBitmap - 안경 영상 프레임(I420 YUV)을 ARGB 비트맵으로 바꾼다.
//
// StreamConfiguration(compressVideo = false)이면 SDK가 폰에서 디코드한 YUV를 준다.
// SDK 0.x 샘플(YuvToBitmapConverter)이 I420(Y 평면, U 평면, V 평면)으로 다뤘으므로 같은 배치로 읽는다.
// 색이 이상하게(파랑·빨강이 뒤바뀜) 보이면 U/V 순서가 반대(YV12)라는 뜻이니 swapUV를 켠다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect

import android.graphics.Bitmap

object I420ToBitmap {

  fun convert(yuv: ByteArray, width: Int, height: Int, swapUV: Boolean = false): Bitmap? {
    if (width <= 0 || height <= 0 || width % 2 != 0 || height % 2 != 0) return null
    val frame = width * height
    if (yuv.size < frame + frame / 2) return null

    val quarter = frame / 4
    val uOff = if (swapUV) frame + quarter else frame
    val vOff = if (swapUV) frame else frame + quarter
    val half = width / 2
    val out = IntArray(frame)

    var i = 0
    for (row in 0 until height) {
      val uvRow = (row shr 1) * half
      for (col in 0 until width) {
        val uvIdx = uvRow + (col shr 1)
        // BT.709 limited range (SDK 샘플과 같은 계수)
        val y = ((yuv[i].toInt() and 0xFF) - 16) * 1192
        val u = (yuv[uOff + uvIdx].toInt() and 0xFF) - 128
        val v = (yuv[vOff + uvIdx].toInt() and 0xFF) - 128
        val r = clamp((y + 1836 * v) shr 10)
        val g = clamp((y - 218 * u - 546 * v) shr 10)
        val b = clamp((y + 2163 * u) shr 10)
        out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        i++
      }
    }
    return Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
  }

  private fun clamp(x: Int): Int = if (x < 0) 0 else if (x > 255) 255 else x
}
