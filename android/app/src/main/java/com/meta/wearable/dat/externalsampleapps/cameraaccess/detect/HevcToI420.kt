// HevcToI420 - 안경이 보낸 압축 영상 프레임을 직접 디코드해 I420 바이트로 꺼낸다.
//
// 실제 안경은 HEVC를 보내지만, MockDevice(가짜 안경)는 넣어 준 동영상 파일의 코덱(H.264 등)을
// 그대로 흘려보낸다. 그래서 첫 설정 프레임(VPS/SPS/PPS)을 보고 HEVC/H.264를 골라 디코더를 만든다.
//
// Surface 없이 MediaCodec을 돌리고, 출력 버퍼를 getOutputImage()(YUV_420_888)로 읽어
// I420(Y, U, V 평면 순서)으로 복사한 뒤 YOLO 루프로 넘긴다. 전용 스레드에서 동기 방식으로 동작한다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.util.Log

class HevcToI420(
    val width: Int,
    val height: Int,
    private val onFrame: (data: ByteArray, width: Int, height: Int) -> Unit,
) {
  companion object {
    private const val TAG = "CameraAccess:HevcToI420"
    private const val INPUT_TIMEOUT_US = 20_000L
  }

  private enum class Codec(val mime: String, val softwareName: String) {
    HEVC(MediaFormat.MIMETYPE_VIDEO_HEVC, "c2.android.hevc.decoder"),
    AVC(MediaFormat.MIMETYPE_VIDEO_AVC, "c2.android.avc.decoder"),
  }

  private val thread = HandlerThread("hevc-to-i420").apply { start() }
  private val handler = Handler(thread.looper)
  private var codec: MediaCodec? = null
  private var kind: Codec? = null
  private var released = false
  private var buffer = ByteArray(0)
  private var outputCount = 0L
  private var inputCount = 0L

  /** [isConfig]: 파라미터 셋(VPS/SPS/PPS)만 담긴 설정 프레임이면 true. 설정 프레임 전의 데이터는 버린다. */
  fun decode(data: ByteArray, presentationTimeUs: Long, isConfig: Boolean) {
    handler.post { feed(data, presentationTimeUs, isConfig) }
  }

  fun release() {
    handler.post {
      released = true
      try {
        codec?.stop()
      } catch (_: Exception) {}
      codec?.release()
      codec = null
    }
    thread.quitSafely()
  }

  private fun feed(data: ByteArray, pts: Long, isConfig: Boolean) {
    if (released) return
    val nals = splitNals(data)
    if (codec == null) {
      if (!isConfig) return
      val detected = detectCodec(data, nals) ?: return
      if (!startCodec(detected)) return
    }
    val c = codec ?: return
    val k = kind ?: return
    try {
      // 소프트웨어 디코더는 입력 버퍼 하나에 NAL 하나만 처리하는 경우가 있어 NAL 단위로 나눠 넣는다.
      for ((start, end) in nals) {
        val header = start + startCodeLength(data, start)
        if (header >= end) continue // 빈 NAL
        val nalIsConfig = isConfigNal(k, data[header].toInt())
        val index = c.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (index < 0) {
          Log.w(TAG, "no input buffer (dropped NAL)")
          drain(c)
          continue
        }
        val input = c.getInputBuffer(index)!!
        input.clear()
        input.put(data, start, end - start)
        val flags = if (nalIsConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
        c.queueInputBuffer(index, 0, end - start, pts, flags)
        drain(c)
      }
      inputCount++
      if (inputCount <= 3 || inputCount % 100 == 0L) {
        Log.i(TAG, "frame #$inputCount config=$isConfig bytes=${data.size}, decoded=$outputCount")
      }
    } catch (e: Exception) {
      Log.e(TAG, "decode failed", e)
    }
  }

  /** 설정 프레임의 첫 NAL 헤더로 코덱을 판별한다. HEVC VPS/SPS(32·33) 또는 H.264 SPS(7). */
  private fun detectCodec(data: ByteArray, nals: List<Pair<Int, Int>>): Codec? {
    for ((start, end) in nals) {
      val header = start + startCodeLength(data, start)
      if (header >= end) continue
      val b = data[header].toInt() and 0xFF
      val hevcType = (b shr 1) and 0x3F
      if (hevcType == 32 || hevcType == 33) return Codec.HEVC
      if ((b and 0x1F) == 7 && (b and 0x80) == 0) return Codec.AVC
    }
    Log.w(TAG, "could not detect codec from config frame")
    return null
  }

  private fun isConfigNal(k: Codec, headerByte: Int): Boolean =
      when (k) {
        Codec.HEVC -> ((headerByte shr 1) and 0x3F) in 32..34 // VPS, SPS, PPS
        Codec.AVC -> (headerByte and 0x1F) in 7..8 // SPS, PPS
      }

  private fun startCodec(k: Codec): Boolean =
      try {
        val format =
            MediaFormat.createVideoFormat(k.mime, width, height).apply {
              setInteger(
                  MediaFormat.KEY_COLOR_FORMAT,
                  MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
              )
            }
        // 소프트웨어 디코더 우선: 에뮬레이터의 goldfish 디코더는 Surface 없이 출력을 안 낸다.
        val c =
            try {
              MediaCodec.createByCodecName(k.softwareName)
            } catch (e: Exception) {
              MediaCodec.createDecoderByType(k.mime)
            }
        c.configure(format, null, null, 0)
        c.start()
        codec = c
        kind = k
        Log.i(TAG, "decoder started: ${c.name} ($k) ${width}x$height")
        true
      } catch (e: Exception) {
        Log.e(TAG, "decoder start failed", e)
        false
      }

  private fun drain(c: MediaCodec) {
    val info = MediaCodec.BufferInfo()
    while (true) {
      val index = c.dequeueOutputBuffer(info, 0)
      if (index < 0) {
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          Log.i(TAG, "output format: ${c.outputFormat}")
          continue
        }
        return
      }
      try {
        if (info.size > 0) {
          c.getOutputImage(index)?.use { image ->
            val bytes = toI420(image)
            outputCount++
            if (outputCount == 1L) Log.i(TAG, "first decoded image ${image.width}x${image.height}")
            onFrame(bytes, image.cropRect.width(), image.cropRect.height())
          }
        }
      } finally {
        c.releaseOutputBuffer(index, false)
      }
    }
  }

  /** Annex-B 시작 코드(00 00 01 / 00 00 00 01) 기준으로 [시작 코드 포함 시작, 끝) 구간을 나눈다. */
  private fun splitNals(data: ByteArray): List<Pair<Int, Int>> {
    val starts = ArrayList<Int>()
    var i = 0
    while (i + 2 < data.size) {
      if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
        val s = if (i > 0 && data[i - 1].toInt() == 0) i - 1 else i
        starts.add(s)
        i += 3
      } else {
        i++
      }
    }
    if (starts.isEmpty()) return listOf(0 to data.size)
    return starts.mapIndexed { k, s -> s to if (k + 1 < starts.size) starts[k + 1] else data.size }
  }

  private fun startCodeLength(data: ByteArray, start: Int): Int =
      if (data[start + 2].toInt() == 1) 3 else 4

  /** YUV_420_888 Image → I420 (crop, 행·픽셀 stride를 고려해 복사). 매 프레임 새 배열을 만든다. */
  private fun toI420(image: Image): ByteArray {
    val crop = image.cropRect
    val w = crop.width()
    val h = crop.height()
    val out = ByteArray(w * h * 3 / 2)
    var pos = 0
    for ((i, plane) in image.planes.withIndex()) {
      val sub = if (i == 0) 1 else 2
      val pw = w / sub
      val ph = h / sub
      val x0 = crop.left / sub
      val y0 = crop.top / sub
      val buf = plane.buffer
      val rowStride = plane.rowStride
      val pixelStride = plane.pixelStride
      val rowLen = (pw - 1) * pixelStride + 1
      if (buffer.size < rowLen) buffer = ByteArray(rowLen)
      for (row in 0 until ph) {
        buf.position((y0 + row) * rowStride + x0 * pixelStride)
        if (pixelStride == 1) {
          buf.get(out, pos, pw)
          pos += pw
        } else {
          buf.get(buffer, 0, rowLen)
          for (col in 0 until pw) out[pos++] = buffer[col * pixelStride]
        }
      }
    }
    return out
  }
}
