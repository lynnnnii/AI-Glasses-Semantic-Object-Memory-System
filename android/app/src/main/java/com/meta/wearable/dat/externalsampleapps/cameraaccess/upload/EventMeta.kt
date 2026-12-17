// EventMeta - 내려놓음 이벤트를 서버(POST /v1/events)로 보낼 meta JSON으로 만든다.
//
// 기존 키프레임 JSON 필드는 이름 그대로 두고, 서버가 요청한 필드를 맨 위 수준에 더한다.
//   필수: eventId, deviceId, sessionId, releaseEpochMs(사진 있는 PLACED만), confirmEpochMs
//   권장: appearance(192차원 외형 벡터, 없으면 뺌), confidence(YOLO 원래 점수 0~1)
// 시각: PlacementDetector는 SystemClock.elapsedRealtime() 기준이라, 만들 때 epoch(Unix ms)로 바꾼다.
// PLACED 사진: 안경 고화질 원본을 keyframe으로 보내고, 스트림 박스는 해상도 비율로 늘려 box로 보낸다 (scaleBox).

package com.meta.wearable.dat.externalsampleapps.cameraaccess.upload

import android.content.Context
import android.os.SystemClock
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector
import org.json.JSONArray
import org.json.JSONObject

object EventMeta {

  /** 폰마다 고정된 ID (처음 부를 때 만들어 저장). 이벤트 전송과 질의에 같이 쓴다 */
  fun deviceId(context: Context): String {
    val p = context.getSharedPreferences("upload", Context.MODE_PRIVATE)
    return p.getString("deviceId", null)
        ?: java.util.UUID.randomUUID().toString().also { p.edit().putString("deviceId", it).apply() }
  }

  /** elapsedRealtime → epoch ms 차이. 만드는 순간에 한 번 구해 같은 이벤트의 시각에 똑같이 더한다 */
  fun epochOffset(): Long = System.currentTimeMillis() - SystemClock.elapsedRealtime()

  /**
   * 모든 이벤트에 공통으로 들어가는 필드.
   * 사진 없는 이벤트(PICKED_UP, UNCERTAIN, REIDENTIFIED)는 이것만 보낸다. releaseEpochMs는 넣지 않는다.
   */
  fun base(
      e: PlacementDetector.Event,
      sessionId: String,
      deviceId: String,
      offset: Long,
      confidence: Float = e.score,
  ): JSONObject {
    val json =
        JSONObject()
            .put("event", e.type.name)
            .put("label", e.label)
            .put("objectKey", e.key)
            .put("trackId", e.trackId)
            .put("eventId", e.eventId)
            .put("sessionId", sessionId)
            .put("deviceId", deviceId)
            .put("confirmEpochMs", e.confirmMs + offset)
            .put("hand", e.handSide ?: JSONObject.NULL)
            .put("visibleAtConfirm", e.visibleAtConfirm)
            .put("reason", e.reason)
    if (confidence > 0f && confidence.isFinite()) json.put("confidence", confidence.coerceIn(0f, 1f).toDouble())
    appearanceArray(e.appearance)?.let { json.put("appearance", it) }
    return json
  }

  /**
   * 스트림(저화질) 박스 [l, t, r, b]를 고화질 사진 좌표로 늘린다. 서버는 이 박스를 힌트로만 쓴다
   * (촬영 사이 고개가 움직이면 조금 어긋남). 가로/세로 방향이 다르면 비율로 옮길 수 없어 null.
   */
  fun scaleBox(box: FloatArray, lowW: Int, lowH: Int, highW: Int, highH: Int): FloatArray? {
    if ((lowW > lowH) != (highW > highH)) return null
    val sx = highW.toFloat() / lowW
    val sy = highH.toFloat() / lowH
    return floatArrayOf(box[0] * sx, box[1] * sy, box[2] * sx, box[3] * sy)
  }

  /** 외형 벡터를 JSON 배열로. 벡터가 없거나 값이 이상하면 null (필드를 뺀다) */
  fun appearanceArray(a: FloatArray?): JSONArray? {
    if (a == null || a.isEmpty() || a.any { !it.isFinite() }) return null
    return JSONArray().apply { for (v in a) put(v.toDouble()) }
  }
}
