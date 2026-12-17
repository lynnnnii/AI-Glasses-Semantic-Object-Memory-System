// QueryClient - "내 지갑 어디 있어?"를 서버(POST /v1/query)에 묻는다.
//
// 서버가 질문 해석, 검색, 답 문장까지 만들어 준다. 앱은 speech를 그대로 읽어 주고, 사진은 images[].url로 받아 보여 준다.
// 주소·토큰은 이벤트 전송과 같은 BuildConfig.EVENT_SERVER_URL / EVENT_SERVER_TOKEN.
// "내 거 아니야": 서버가 함께 준 다른 후보(others)를 차례로 보여 주고, 확정 안 된 답이면 서버에 no를 알린다
//   (POST /v1/objects/{id}/confirm). 서버 스키마 설명대로 앱은 no만 보낸다.
// 네트워크를 쓰므로 메인 스레드에서 부르지 않는다 (Dispatchers.IO).

package com.meta.wearable.dat.externalsampleapps.cameraaccess.upload

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.meta.wearable.dat.externalsampleapps.cameraaccess.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

object QueryClient {
  private val base = BuildConfig.EVENT_SERVER_URL.trimEnd('/')
  private val token = BuildConfig.EVENT_SERVER_TOKEN

  /**
   * [speech] 읽어 줄 답, [result] found / provisional / lost_track / no_record / unknown_object.
   * [objectId]·[eventId] 답한 물건과 근거 이벤트, [candidateId] 이 기록이 등록 물건인지 확정 안 됐을 때 그 등록 물건,
   * [others] 같은 질문에 해당하는 다른 물건 (최근 순)
   */
  class Answer(
      val speech: String,
      val result: String,
      val image: Image?,
      val objectId: Int?,
      val eventId: Int?,
      val candidateId: Int?,
      val others: List<Other>,
  )

  /** 다른 후보 한 건. 사진은 그 이벤트의 키프레임 */
  class Other(val objectId: Int, val name: String, val eventId: Int, val placedAtText: String, val caption: String?) {
    val image: Image
      get() = Image("/v1/events/$eventId/keyframe.jpg", null)

    val speech: String
      get() = "다른 기록이에요. $name, $placedAtText" + (caption?.let { ", $it" } ?: "") + ". 이거 맞아요?"
  }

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
            .put("max_others", MAX_OTHERS)
    return parse(JSONObject(request("$base/v1/query", body.toString()).decodeToString()))
  }

  /** 서버 응답(AppAnswer) → Answer. 네트워크 없이 확인할 수 있게 따로 둔다 */
  fun parse(json: JSONObject): Answer {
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
        objectId = json.optJSONObject("object")?.optInt("id"),
        eventId = json.optIntOrNull("event_id"),
        candidateId = json.optJSONObject("candidate")?.optInt("id"),
        others = parseOthers(json.optJSONArray("others")),
    )
  }

  private fun parseOthers(a: JSONArray?): List<Other> =
      (0 until (a?.length() ?: 0)).mapNotNull { i ->
        val o = a!!.getJSONObject(i)
        val obj = o.optJSONObject("object") ?: return@mapNotNull null
        Other(
            objectId = obj.getInt("id"),
            name = obj.optString("alias").takeIf { it.isNotEmpty() && it != "null" } ?: obj.optString("name"),
            eventId = o.getInt("event_id"),
            placedAtText = o.optString("placed_at_text"),
            caption = o.optJSONObject("place")?.optString("caption")?.takeIf { it.isNotEmpty() && it != "null" },
        )
      }

  private fun JSONObject.optIntOrNull(key: String): Int? = if (has(key) && !isNull(key)) getInt(key) else null

  /** "내 거 아니야": 기록 [objectId]가 등록 물건 [candidateId]가 아니라고 서버에 알린다 */
  fun confirmNotMine(objectId: Int, candidateId: Int, eventId: Int?) {
    val body = JSONObject().put("candidate", candidateId).put("answer", "no")
    if (eventId != null) body.put("event_id", eventId)
    request("$base/v1/objects/$objectId/confirm", body.toString())
  }

  /** 질문 대신 "이거 내 거 아닌데", "다른 거" 같은 말인지 (그러면 새로 묻지 않고 다음 후보를 보여 준다) */
  fun isNotMine(text: String): Boolean = NOT_MINE.containsMatchIn(text.replace(" ", ""))

  private const val MAX_OTHERS = 5
  private val NOT_MINE = Regex("내(거|꺼|것)(가|는)?아니|아닌데|아니야|아니잖|다른(거|것|사진|데|곳)|딴(거|것)")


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
