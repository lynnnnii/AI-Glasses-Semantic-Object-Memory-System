// HandTracker - MediaPipe Hand Landmarker로 손 21개 관절점을 찾고, 프레임 사이에 같은 손에 같은 ID를 붙인다.
//
// - VIDEO 모드: MediaPipe가 이전 프레임의 손 위치를 이용해 다음 프레임을 빠르게 추적한다.
// - ID 추적: BoxTracker로 손 박스를 이어 붙인다. 손이 잠깐 안 보여도 MAX_LOST_MS 동안은 같은 ID를 유지한다.
// - 왼손/오른손: MediaPipe의 왼/오 판정은 셀카(손바닥이 보이는) 영상 기준이라 1인칭 영상(손등이 보임)에서는
//   자주 틀린다. 그래서 아래 근거를 합쳐 손(ID)마다 점수를 누적하고, 그 부호로 왼/오를 정한다.
//     1) 두 손이 함께 보이면 화면 왼쪽에 있는 손이 왼손 (1인칭에서 손이 엇갈리는 경우는 드묾) ← 가장 강함
//     2) 손이 하나면 화면에서의 가로 위치 (왼쪽일수록 왼손)
//     3) MediaPipe 판정 (반전 없는 영상이라 Left/Right를 바꿔서 해석) ← 약하게
//   점수는 지수 이동 평균이라 한 프레임 판정이 틀려도 라벨이 바로 뒤집히지 않는다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.detect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.os.SystemClock
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import kotlin.math.abs

/** 추적 중인 손 하나. 좌표는 모두 입력 비트맵의 픽셀 좌표. */
data class TrackedHand(
    val id: Int,
    /** "왼손" / "오른손" (1인칭 기준) */
    val side: String,
    /** 왼/오 판정 확신도 0~1 (누적 점수의 크기) */
    val sideScore: Float,
    /** 21개 관절점 (0 = 손목, 4 = 엄지 끝, 8 = 검지 끝, …) */
    val landmarks: List<PointF>,
    val box: RectF,
    /** 최근 손바닥 중심 위치들 (오래된 것 → 최근 것), 이동 경로 표시용 */
    val trail: List<PointF>,
)

data class HandResult(val hands: List<TrackedHand>, val inferenceMs: Float)

class HandTracker(context: Context, modelAsset: String = "hand_landmarker.task", gpu: Boolean = false) : AutoCloseable {
  companion object {
    /** 손 관절 연결선 (MediaPipe 표준 21점 구조) */
    val CONNECTIONS =
        listOf(
            0 to 1, 1 to 2, 2 to 3, 3 to 4, // 엄지
            0 to 5, 5 to 6, 6 to 7, 7 to 8, // 검지
            5 to 9, 9 to 10, 10 to 11, 11 to 12, // 중지
            9 to 13, 13 to 14, 14 to 15, 15 to 16, // 약지
            13 to 17, 0 to 17, 17 to 18, 18 to 19, 19 to 20, // 새끼 + 손바닥
        )
    private const val MAX_HANDS = 2
    /** 손이 이 시간 넘게 안 보이면 ID를 버린다 (물건을 쥐어 손이 가려지는 경우 대비해 넉넉히) */
    private const val MAX_LOST_MS = 1500L
    // 왼/오 근거 가중치 (양수 = 오른손 쪽)
    private const val W_PAIR = 1.0f
    private const val W_POSITION = 0.6f
    private const val W_MEDIAPIPE = 0.3f
    /** 누적 점수 갱신 비율 (작을수록 라벨이 천천히 바뀜) */
    private const val SIDE_ALPHA = 0.25f
  }

  private val landmarker: HandLandmarker
  private val tracker = BoxTracker(maxLostMs = MAX_LOST_MS)
  /** 트랙 ID → 왼/오 누적 점수 (양수 = 오른손) */
  private val sideVotes = HashMap<Int, Float>()
  private var lastTimestampMs = 0L

  init {
    val base =
        BaseOptions.builder()
            .setModelAssetPath(modelAsset)
            .apply { if (gpu) setDelegate(com.google.mediapipe.tasks.core.Delegate.GPU) }
            .build()
    val options =
        HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.VIDEO)
            .setNumHands(MAX_HANDS)
            .setMinHandDetectionConfidence(0.3f)
            .setMinHandPresenceConfidence(0.3f)
            .setMinTrackingConfidence(0.3f)
            .build()
    landmarker = HandLandmarker.createFromOptions(context, options)
  }

  @Synchronized
  fun detect(bitmap: Bitmap): HandResult {
    val w = bitmap.width.toFloat()
    val h = bitmap.height.toFloat()
    // VIDEO 모드는 타임스탬프가 반드시 증가해야 한다.
    val now = SystemClock.uptimeMillis()
    val ts = maxOf(now, lastTimestampMs + 1)
    lastTimestampMs = ts

    val t0 = SystemClock.elapsedRealtimeNanos()
    val result = landmarker.detectForVideo(BitmapImageBuilder(bitmap).build(), ts)
    val inferenceMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6f

    val pointsList = result.landmarks().map { lms -> lms.map { PointF(it.x() * w, it.y() * h) } }
    val boxes =
        pointsList.map { pts ->
          RectF(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
        }
    val centers = pointsList.map { palmCenter(it) }
    val tracks = tracker.update(boxes, List(boxes.size) { 0 }, now, centers)

    // 이번 프레임의 왼/오 근거 (양수 = 오른손)
    val evidence =
        pointsList.indices.map { i ->
          var e = 0f
          var wsum = 0f
          // 1) 두 손이 함께 보이면 가로 위치 순서
          if (pointsList.size == 2) {
            val other = 1 - i
            e += if (centers[i].x > centers[other].x) W_PAIR else -W_PAIR
            wsum += W_PAIR
          } else {
            // 2) 손이 하나면 화면 가로 위치 (-1 = 왼쪽 끝, +1 = 오른쪽 끝)
            val pos = ((centers[i].x / w - 0.5f) * 2f).coerceIn(-1f, 1f)
            e += W_POSITION * pos
            wsum += W_POSITION
          }
          // 3) MediaPipe 판정: 셀카 기준이므로 "Left" = 1인칭 오른손
          val cat = result.handedness().getOrNull(i)?.firstOrNull()
          val mp =
              when (cat?.categoryName()) {
                "Left" -> cat.score()
                "Right" -> -cat.score()
                else -> 0f
              }
          e += W_MEDIAPIPE * mp
          wsum += W_MEDIAPIPE
          e / wsum
        }

    // 사라진 트랙의 점수는 정리
    sideVotes.keys.retainAll(tracker.activeIds)

    val hands =
        tracks.mapIndexed { i, track ->
          val prev = sideVotes[track.id]
          val vote = if (prev == null) evidence[i] else prev * (1 - SIDE_ALPHA) + evidence[i] * SIDE_ALPHA
          sideVotes[track.id] = vote
          TrackedHand(
              id = track.id,
              side = if (vote >= 0f) "오른손" else "왼손",
              sideScore = abs(vote).coerceAtMost(1f),
              landmarks = pointsList[i],
              box = boxes[i],
              trail = track.trail.toList(),
          )
        }
    return HandResult(hands, inferenceMs)
  }

  /** 손목(0)과 검지·중지·약지·새끼 뿌리(5, 9, 13, 17)의 평균 = 손바닥 중심 */
  private fun palmCenter(p: List<PointF>): PointF {
    val idx = intArrayOf(0, 5, 9, 13, 17)
    return PointF(idx.map { p[it].x }.average().toFloat(), idx.map { p[it].y }.average().toFloat())
  }

  @Synchronized
  override fun close() {
    landmarker.close()
  }
}
