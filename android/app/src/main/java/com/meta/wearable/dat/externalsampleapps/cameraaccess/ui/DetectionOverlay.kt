// DetectionOverlay - 안경 프레임 위에 YOLO 박스, 손 관절·추적 경로, 속도 정보를 그린다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.ui

import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meta.wearable.dat.externalsampleapps.cameraaccess.camera.CameraViewModel
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.HandTracker
import com.meta.wearable.dat.externalsampleapps.cameraaccess.detect.placement.PlacementDetector

private val ClassColors = listOf(Color(0xFF26C6DA), Color(0xFFFFA726), Color(0xFFAB47BC), Color(0xFF66BB6A))

/** 왼손 초록, 오른손 분홍 (물체 박스 색과 겹치지 않게) */
private fun handColor(side: String): Color =
    when (side) {
      "왼손" -> Color(0xFF00E676)
      "오른손" -> Color(0xFFFF4081)
      else -> Color(0xFFFFEB3B)
    }

/** 내려놓음 상태 기계 상태의 화면 표시 이름 */
private fun stateName(s: PlacementDetector.State): String =
    when (s) {
      PlacementDetector.State.IDLE -> "대기"
      PlacementDetector.State.CONTACT -> "접촉"
      PlacementDetector.State.HELD -> "쥠"
      PlacementDetector.State.RELEASE -> "뗌"
      PlacementDetector.State.PLACEMENT_PENDING -> "놓음 확인 중"
      PlacementDetector.State.PLACED -> "놓음"
      PlacementDetector.State.UNCERTAIN -> "불확실"
    }

/** elapsedRealtime(ms) → "HH:mm:ss" */
private fun wallClock(elapsedMs: Long): String {
  val wall = System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - elapsedMs)
  return java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.KOREA).format(java.util.Date(wall))
}

/** 화면 오른쪽 아래: 최근 내려놓음 이벤트와 고른 대표 프레임 */
@Composable
private fun PlacementPanel(logs: List<CameraViewModel.PlacementLog>, modifier: Modifier = Modifier) {
  if (logs.isEmpty()) return
  Column(
      modifier =
          modifier
              .clip(RoundedCornerShape(12.dp))
              .background(Color.Black.copy(alpha = 0.6f))
              .padding(8.dp)
              .width(170.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    val latest = logs.firstOrNull { it.thumbnail != null }
    latest?.thumbnail?.let {
      Image(
          bitmap = it.asImageBitmap(),
          contentDescription = "대표 프레임",
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxWidth(),
      )
    }
    for (l in logs) {
      val text =
          when (l.type) {
            PlacementDetector.EventType.PLACED ->
                if (l.score != null) "${l.timeText} 기억#${l.key} ${l.label} 놓음 (점수 %.2f, 후보 %d)".format(l.score, l.candidates)
                else "${l.timeText} 기억#${l.key} ${l.label} 놓음 · ${l.reason}"
            PlacementDetector.EventType.REIDENTIFIED -> "${l.timeText} 기억#${l.key} ${l.label} 다시 찾음 · ${l.reason}"
            PlacementDetector.EventType.PICKED_UP -> "${l.timeText} 기억#${l.key} ${l.label} 다시 집음"
            PlacementDetector.EventType.UNCERTAIN -> "${l.timeText} ${l.label} 불확실 · ${l.reason}"
          }
      Text(
          text,
          color =
              when (l.type) {
                PlacementDetector.EventType.PLACED -> Color(0xFFFFEB3B)
                PlacementDetector.EventType.REIDENTIFIED -> Color(0xFF80DEEA)
                PlacementDetector.EventType.PICKED_UP -> Color(0xFFFFCC80)
                PlacementDetector.EventType.UNCERTAIN -> Color(0xFFBDBDBD)
              },
          fontSize = 11.sp,
      )
    }
  }
}

@Composable
fun DetectionPreview(cameraViewModel: CameraViewModel, modifier: Modifier = Modifier) {
  val frame by cameraViewModel.detectionFrame.collectAsStateWithLifecycle()
  val placementLogs by cameraViewModel.placementLogs.collectAsStateWithLifecycle()
  val error by cameraViewModel.detectorError.collectAsStateWithLifecycle()
  var threshold by remember { mutableFloatStateOf(cameraViewModel.confidenceThreshold) }
  var swapUV by remember { mutableStateOf(cameraViewModel.swapUV) }
  var handsOn by remember { mutableStateOf(cameraViewModel.handsEnabled) }
  var v2On by remember { mutableStateOf(cameraViewModel.useV2) }
  var saveOn by remember { mutableStateOf(cameraViewModel.powerSave) }
  var zoomOn by remember { mutableStateOf(cameraViewModel.handZoom) }
  var infoOpen by remember { mutableStateOf(false) }

  Box(modifier = modifier) {
    frame?.let { f ->
      val bmp = f.bitmap
      Image(
          bitmap = bmp.asImageBitmap(),
          contentDescription = null,
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize(),
      )
      Canvas(modifier = Modifier.fillMaxSize()) {
        // Image(Fit)와 같은 방식으로 비트맵 좌표 → 화면 좌표
        val s = minOf(size.width / bmp.width, size.height / bmp.height)
        val ox = (size.width - bmp.width * s) / 2
        val oy = (size.height - bmp.height * s) / 2
        fun map(p: PointF) = Offset(ox + p.x * s, oy + p.y * s)

        val labelPaint =
            android.graphics.Paint().apply {
              textSize = 14.sp.toPx()
              isAntiAlias = true
              isFakeBoldText = true
            }

        // 물체 (YOLO + 추적 ID): 이동 경로, 박스, "#ID 이름 점수" 라벨
        for (o in f.objects) {
          val d = o.detection
          val color = ClassColors[d.classId % ClassColors.size]
          for (k in 1 until o.trail.size) {
            drawLine(
                color = color.copy(alpha = k.toFloat() / o.trail.size),
                start = map(o.trail[k - 1]),
                end = map(o.trail[k]),
                strokeWidth = 3.dp.toPx(),
            )
          }
          drawRect(
              color = color,
              topLeft = Offset(ox + d.box.left * s, oy + d.box.top * s),
              size = Size(d.box.width() * s, d.box.height() * s),
              style = Stroke(width = 3.dp.toPx()),
          )
          labelPaint.color = color.toArgb()
          val st =
              f.placement[o.id]?.let { s ->
                val mem = s.placedAtMs?.let { " · 기억#${s.key} ${wallClock(it)} 놓음" } ?: ""
                " · ${stateName(s.state)}$mem"
              } ?: ""
          // v2: 손에 있음 / 놓여 있음 / 사라짐 확률
          val pr = f.probs[o.id]?.let { " · 손%.0f 놓임%.0f 사라짐%.0f".format(it[0] * 100, it[1] * 100, it[2] * 100) } ?: ""
          drawContext.canvas.nativeCanvas.drawText(
              "#${o.id} ${d.label} ${(d.score * 100).toInt()}%$st$pr",
              ox + d.box.left * s,
              oy + d.box.bottom * s + 16.dp.toPx(),
              labelPaint,
          )
        }

        // 손: 이동 경로(손바닥 중심), 관절 연결선, 관절점, ID 라벨
        for (hand in f.hands?.hands.orEmpty()) {
          val color = handColor(hand.side)
          for (k in 1 until hand.trail.size) {
            drawLine(
                color = color.copy(alpha = k.toFloat() / hand.trail.size),
                start = map(hand.trail[k - 1]),
                end = map(hand.trail[k]),
                strokeWidth = 4.dp.toPx(),
            )
          }
          for ((a, b) in HandTracker.CONNECTIONS) {
            drawLine(
                color = color,
                start = map(hand.landmarks[a]),
                end = map(hand.landmarks[b]),
                strokeWidth = 2.dp.toPx(),
            )
          }
          for (p in hand.landmarks) {
            drawCircle(color = Color.White, radius = 3.dp.toPx(), center = map(p))
          }
          labelPaint.color = color.toArgb()
          drawContext.canvas.nativeCanvas.drawText(
              "#${hand.id} ${hand.side}",
              ox + hand.box.left * s,
              oy + hand.box.top * s - 6.dp.toPx(),
              labelPaint,
          )
        }
      }
    }

    PlacementPanel(
        placementLogs,
        Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 12.dp, bottom = 120.dp),
    )

    // 정보 패널 (상단 바 아래). 기본은 접어 두고 처리 속도만 보인다. 누르면 펼침
    Column(
        modifier =
            Modifier.align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(start = 12.dp, top = 64.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable { infoOpen = !infoOpen }
                .padding(10.dp)
                .width(if (infoOpen) 250.dp else 130.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      val small = 13.sp
      Text(
          if (infoOpen) "▴ 접기" else "▾ 정보 · %.1f fps".format(frame?.detectFps ?: 0f),
          color = Color.White,
          fontSize = small,
          fontWeight = FontWeight.Bold,
      )
      if (!infoOpen) return@Column
      if (error != null) {
        Text(error!!, color = Color(0xFFFF5252), fontSize = small)
      }
      if (frame == null) {
        Text(if (error == null) "프레임 기다리는 중…" else "", color = Color.White, fontSize = small)
      } else {
        val f = frame!!
        Text(
            "프레임 ${f.bitmap.width}x${f.bitmap.height} · 수신 %.1f fps · 처리 %.1f fps"
                .format(f.streamFps, f.detectFps),
            color = Color.White,
            fontSize = small,
        )
        Text(
            (if (f.yoloSkipped) "절전 프레임 (YOLO 쉼) · 손 %.0f ms".format(f.hands?.inferenceMs ?: 0f)
            else
                "프레임당 %.0f ms · 변환 %.0f · 동시 실행 [YOLO %.0f+%.0f ∥ 손 %.0f ∥ 손 주변 확대 %.0f]"
                    .format(
                        f.totalMs,
                        f.convertMs,
                        f.result.preMs,
                        f.result.inferenceMs,
                        f.hands?.inferenceMs ?: 0f,
                        f.roiMs,
                    )),
            color = Color.White,
            fontSize = small,
        )
        f.hands?.let { hr ->
          Text("손 %d개".format(hr.hands.size), color = Color.White, fontSize = small)
          for (hand in hr.hands) {
            Text(
                "손 #${hand.id} ${hand.side} (확신 ${(hand.sideScore * 100).toInt()}%)",
                color = handColor(hand.side),
                fontSize = small,
                fontWeight = FontWeight.Bold,
            )
          }
        }
        if (f.objects.isEmpty()) {
          Text("물체 탐지 없음", color = Color.White.copy(alpha = 0.7f), fontSize = small)
        } else {
          for (o in f.objects) {
            Text(
                "물체 #${o.id} ${o.detection.label} ${(o.detection.score * 100).toInt()}%% · %.1f초째"
                    .format(o.ageMs / 1000f),
                color = ClassColors[o.detection.classId % ClassColors.size],
                fontSize = small,
                fontWeight = FontWeight.Bold,
            )
          }
        }
      }
      Text("추적 기준 점수 ${(threshold * 100).toInt()}% (BoT-SORT)", color = Color.White, fontSize = small)
      Slider(
          value = threshold,
          onValueChange = {
            threshold = it
            cameraViewModel.confidenceThreshold = it
          },
          valueRange = 0.1f..0.9f,
      )
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("손 추적 (MediaPipe)", color = Color.White, fontSize = small, modifier = Modifier.weight(1f))
        Switch(
            checked = handsOn,
            onCheckedChange = {
              handsOn = it
              cameraViewModel.handsEnabled = it
            },
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (v2On) "판단 v2 (확률)" else "판단 v1 (규칙)", color = Color.White, fontSize = small, modifier = Modifier.weight(1f))
        Switch(
            checked = v2On,
            onCheckedChange = {
              v2On = it
              cameraViewModel.useV2 = it
            },
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("손 주변 확대 탐지 (느려짐)", color = Color.White, fontSize = small, modifier = Modifier.weight(1f))
        Switch(
            checked = zoomOn,
            onCheckedChange = {
              zoomOn = it
              cameraViewModel.handZoom = it
            },
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("절전 (손 없으면 YOLO 1/3)", color = Color.White, fontSize = small, modifier = Modifier.weight(1f))
        Switch(
            checked = saveOn,
            onCheckedChange = {
              saveOn = it
              cameraViewModel.powerSave = it
            },
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("색이 이상하면 U/V 바꾸기", color = Color.White, fontSize = small, modifier = Modifier.weight(1f))
        Switch(
            checked = swapUV,
            onCheckedChange = {
              swapUV = it
              cameraViewModel.swapUV = it
            },
        )
      }
    }
  }
}
