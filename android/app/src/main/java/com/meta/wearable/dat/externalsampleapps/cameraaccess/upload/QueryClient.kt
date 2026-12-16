// QueryClient - "내 지갑 어디 있어?"를 서버(POST /v1/query)에 묻는다.
//
// 서버가 질문 해석, 검색, 답 문장까지 만들어 준다. 앱은 speech를 그대로 읽어 주고, 사진은 images[].url로 받아 보여 준다.
// 주소·토큰은 이벤트 전송과 같은 BuildConfig.EVENT_SERVER_URL / EVENT_SERVER_TOKEN.
// 네트워크를 쓰므로 메인 스레드에서 부르지 않는다 (Dispatchers.IO).

package com.meta.wearable.dat.externalsampleapps.cameraaccess.upload

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.meta.wearable.dat.externalsampleapps.cameraaccess.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

object QueryClient {
  private val base = BuildConfig.EVENT_SERVER_URL.trimEnd('/')
  private val token = BuildConfig.EVENT_SERVER_TOKEN

  /** [speech] 읽어 줄 답, [result] found / provisional / lost_track / no_record / unknown_object */
  class Answer(val speech: String, val result: String, val image: Image?)

  /** 근거 사진. [boxNorm] 사진 안 물건 위치 [왼, 위, 오른, 아래] 0~1 (없으면 null) */
  class Image(val url: String, val boxNorm: FloatArray?)

  val configured: Boolean
    get() = base.isNotEmpty()

  fun ask(question: String, deviceId: String): Answer {
    val body =
        JSONObject()
            .put("q", question.trim().take(200))
            .put("now_ms", System.currentTimeMillis())
            .put("device_id", deviceId)
    val json = JSONObject(request("$base/v1/query", body.toString()).decodeToString())
    val images = json.optJSONArray("images")
    val picked =
        images?.let { a ->
          (0 until a.length()).map { a.getJSONObject(it) }.sortedBy { if (it.optString("kind") == "keyframe") 0 else 1 }.firstOrNull()
        }
    return Answer(
        speech = json.getString("speech"),
        result = json.optString("result"),
        image =
            picked?.let { img ->
              val box = img.optJSONArray("box_norm")?.takeIf { it.length() == 4 }
              Image(
                  url = img.getString("url"),
                  boxNorm = box?.let { b -> FloatArray(4) { b.getDouble(it).toFloat() } },
              )
            },
    )
  }

  fun loadImage(url: String): Bitmap? {
    val full = if (url.startsWith("http")) url else base + (if (url.startsWith("/")) url else "/$url")
    return request(full, null).let { BitmapFactory.decodeByteArray(it, 0, it.size) }
  }

  /** [jsonBody]가 있으면 POST, 없으면 GET. 2xx가 아니면 서버의 detail을 담아 IOException */
  private fun request(url: String, jsonBody: String?): ByteArray {
    val conn = URL(url).openConnection() as HttpURLConnection
    try {
      conn.connectTimeout = 10_000
      conn.readTimeout = 60_000 // 첫 질문은 서버가 모델을 올리느라 느릴 수 있다
      if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
      if (jsonBody != null) {
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
      }
      val code = conn.responseCode
      if (code !in 200..299) {
        val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        throw IOException("HTTP $code ${err.take(300)}")
      }
      return conn.inputStream.use { it.readBytes() }
    } finally {
      conn.disconnect()
    }
  }
}
