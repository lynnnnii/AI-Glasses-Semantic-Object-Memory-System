// EventUploader - 내려놓음 이벤트를 서버(POST /v1/events, multipart/form-data)로 보낸다.
//
// - 보낼 이벤트는 먼저 앱 내부 폴더 outbox/에 파일로 적어 둔다 (meta JSON + 키프레임 경로).
//   보내는 데 성공하면 지우고, 실패하면 남겨 두었다가 다시 보낸다. 앱을 다시 켜도 남은 것부터 보낸다.
// - 다시 보낼 때도 같은 eventId를 쓰므로 서버가 두 번 저장하지 않는다 (이미 받았으면 duplicate: true).
// - 이벤트 순서(PLACED → PICKED_UP)가 바뀌면 서버의 물체 상태가 틀어지므로, 한 번에 하나씩 순서대로 보낸다.
//   앞의 것이 연결 실패·5xx로 막히면 기다렸다가 같은 것을 다시 보낸다.
// - 4xx(422 meta 형식 오류 등, 401/403 제외)는 다시 보내도 같으므로 outbox/rejected/로 옮기고 다음으로 넘어간다.
// - 전송은 Dispatchers.IO에서 한다 (프레임 루프를 막지 않음).

package com.meta.wearable.dat.externalsampleapps.cameraaccess.upload

import android.content.Context
import android.util.Log
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

class EventUploader(
    context: Context,
    /** 예: http://192.168.0.10:8000 (뒤에 /v1/events를 붙인다) */
    baseUrl: String,
    /** 비어 있으면 Authorization 헤더를 넣지 않는다 */
    private val token: String,
    scope: CoroutineScope,
) {
  companion object {
    private const val TAG = "EventUpload"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val RETRY_MIN_MS = 2_000L
    private const val RETRY_MAX_MS = 60_000L
    /** 서버가 받는 키프레임 최대 크기 */
    private const val MAX_KEYFRAME_BYTES = 5L * 1024 * 1024
  }

  private val base = baseUrl.trimEnd('/')
  private val endpoint = "$base/v1/events"
  private val outbox = File(context.filesDir, "outbox").apply { mkdirs() }
  private val rejected = File(outbox, "rejected").apply { mkdirs() }
  private val wake = Channel<Unit>(Channel.CONFLATED)
  private var seq = 0

  init {
    scope.launch(Dispatchers.IO) {
      logHealth()
      run()
    }
  }

  /**
   * 보낼 이벤트를 outbox에 적고 전송을 깨운다. 파일 이름 순서(이벤트 확정 시각 + 일련번호)대로 보낸다.
   * PLACED는 키프레임을 고르느라 약 1초 늦게 들어오므로, 넣은 시각이 아니라 confirmEpochMs로 줄을 세운다.
   * [keyframe]은 PLACED만 필요하다.
   */
  fun enqueue(meta: JSONObject, keyframe: File? = null) {
    val item = JSONObject().put("meta", meta)
    if (keyframe != null) item.put("keyframe", keyframe.absolutePath)
    val id = meta.optString("eventId").ifEmpty { UUID.randomUUID().toString() }
    synchronized(this) {
      val at = meta.optLong("confirmEpochMs", System.currentTimeMillis())
      val name = "%013d_%04d_%s.json".format(at, seq++ % 10000, id)
      val tmp = File(outbox, "$name.tmp")
      tmp.writeText(item.toString())
      tmp.renameTo(File(outbox, name))
    }
    wake.trySend(Unit)
  }

  private suspend fun run() {
    var backoff = RETRY_MIN_MS
    while (true) {
      val next = outbox.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.minByOrNull { it.name }
      if (next == null) {
        wake.receive()
        continue
      }
      when (val r = send(next)) {
        is SendResult.Done -> {
          Log.i(TAG, "sent ${next.name}: ${r.body}")
          next.delete()
          backoff = RETRY_MIN_MS
        }
        is SendResult.Rejected -> {
          Log.w(TAG, "rejected ${next.name}: ${r.reason} (다시 보내지 않음)")
          next.renameTo(File(rejected, next.name))
          backoff = RETRY_MIN_MS
        }
        is SendResult.Retry -> {
          Log.w(TAG, "send failed ${next.name}: ${r.reason}, ${backoff}ms 뒤 다시 보냄")
          delay(backoff)
          backoff = (backoff * 2).coerceAtMost(RETRY_MAX_MS)
        }
      }
    }
  }

  /** 시작할 때 GET /healthz 결과를 남긴다 (Tailscale·개인 DNS·서버 꺼짐을 전송 전에 구분) */
  private fun logHealth() {
    try {
      val conn = URL("$base/healthz").openConnection() as HttpURLConnection
      try {
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        val code = conn.responseCode
        val body = (if (code < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }
        Log.i(TAG, "health $base: HTTP $code ${body.orEmpty().take(200)}")
      } finally {
        conn.disconnect()
      }
    } catch (e: IOException) {
      Log.w(TAG, "health $base failed: ${e.javaClass.simpleName}: ${e.message}")
    }
  }

  private sealed class SendResult {
    class Done(val body: String) : SendResult()
    class Rejected(val reason: String) : SendResult()
    class Retry(val reason: String) : SendResult()
  }

  private fun send(file: File): SendResult {
    val item =
        try {
          JSONObject(file.readText())
        } catch (e: Exception) {
          return SendResult.Rejected("outbox 파일을 읽을 수 없음: ${e.message}")
        }
    val meta = item.optJSONObject("meta") ?: return SendResult.Rejected("meta 없음")
    val keyframe = item.optString("keyframe").takeIf { it.isNotEmpty() }?.let { File(it) }
    if (keyframe != null && (!keyframe.isFile || keyframe.length() > MAX_KEYFRAME_BYTES)) {
      return SendResult.Rejected("키프레임 파일이 없거나 5 MB 초과: $keyframe")
    }

    val boundary = "----ringBoundary" + UUID.randomUUID().toString().replace("-", "")
    val conn =
        try {
          URL(endpoint).openConnection() as HttpURLConnection
        } catch (e: IOException) {
          return SendResult.Retry("연결 실패: ${e.message}")
        }
    return try {
      conn.requestMethod = "POST"
      conn.connectTimeout = CONNECT_TIMEOUT_MS
      conn.readTimeout = READ_TIMEOUT_MS
      conn.doOutput = true
      conn.useCaches = false
      conn.setChunkedStreamingMode(0)
      conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
      conn.setRequestProperty("Accept", "application/json")
      if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")

      DataOutputStream(conn.outputStream.buffered()).use { out ->
        out.writeBytes("--$boundary\r\n")
        out.writeBytes("Content-Disposition: form-data; name=\"meta\"\r\n")
        out.writeBytes("Content-Type: application/json; charset=utf-8\r\n\r\n")
        out.write(meta.toString().toByteArray(Charsets.UTF_8))
        out.writeBytes("\r\n")
        if (keyframe != null) {
          out.writeBytes("--$boundary\r\n")
          out.writeBytes("Content-Disposition: form-data; name=\"keyframe\"; filename=\"${keyframe.name}\"\r\n")
          out.writeBytes("Content-Type: image/jpeg\r\n\r\n")
          keyframe.inputStream().use { it.copyTo(out) }
          out.writeBytes("\r\n")
        }
        out.writeBytes("--$boundary--\r\n")
      }

      val code = conn.responseCode
      val body =
          (if (code < 400) conn.inputStream else conn.errorStream)
              ?.bufferedReader()
              ?.use { it.readText() }
              .orEmpty()
      when {
        code in 200..299 -> SendResult.Done(body)
        // 408 시간 초과, 429 요청 과다는 잠시 뒤 다시 보낸다.
        // 401/403은 토큰 설정 문제라 이벤트를 버리지 않고, 설정을 고친 뒤 다시 보낼 수 있게 남겨 둔다.
        code == 401 || code == 403 || code == 408 || code == 429 || code >= 500 -> SendResult.Retry("HTTP $code $body")
        else -> SendResult.Rejected("HTTP $code $body")
      }
    } catch (e: IOException) {
      SendResult.Retry("${e.javaClass.simpleName}: ${e.message}")
    } finally {
      conn.disconnect()
    }
  }
}
