// FindScreen - 앱의 메인 화면: "내 지갑 어디 있어?"를 묻고 답을 듣는다.
//
// 질문: 아래 큰 마이크 버튼 → 안경 마이크(블루투스 SCO, 없으면 폰 마이크) → 안드로이드 음성 인식(한국어).
//   예시 질문 칩을 누르거나 키보드 버튼으로 글자로도 묻는다.
//   안경 마이크는 카메라 영상과 블루투스 대역을 나눠 쓰므로 한 마디 듣고 바로 놓아준다.
// 답: 서버(QueryClient)의 speech를 크게 보여 주고 TextToSpeech로 읽는다 (안경이 블루투스 오디오면 안경 스피커).
//   답 글자 아래 근거 사진을 화면 폭 가득, 서버가 준 box_norm의 물건이 가운데 오게 자르고 노란 초점 브래킷으로 표시한다.
// "내 거 아니야"(버튼, 또는 "이거 내 거 아닌데" 같은 말): 서버가 같이 준 다른 후보를 하나씩 보여 주고 읽어 준다.
//   확정 안 된 답(등록 물건 후보가 있음)이면 서버에 "아니다"를 알려 다음 답에 반영되게 한다.
// 안경 기록 상태는 위쪽에 작게(기록 중) 또는 배너(꺼짐)로 보여 주고, 미리보기·연결 화면은 그 카드의 버튼으로 연다 (부수 기능).

@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package com.meta.wearable.dat.externalsampleapps.cameraaccess.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.meta.wearable.dat.externalsampleapps.cameraaccess.stream.AudioInputHandler
import com.meta.wearable.dat.externalsampleapps.cameraaccess.upload.EventMeta
import com.meta.wearable.dat.externalsampleapps.cameraaccess.upload.QueryClient
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val TAG = "Query"
private val SUGGESTIONS = listOf("내 지갑 어디 있어?", "내 폰 어디 뒀지?", "지갑 마지막으로 어디 놨어?")

/** 위쪽 안경 카드에 보여 줄 상태. [recording] 지금 물건 놓는 걸 기록 중인지 */
data class GlassesStatus(val title: String, val detail: String, val action: String, val recording: Boolean)

private enum class Phase { Idle, Listening, Thinking, Answer, Error }

@Composable
fun FindScreen(glasses: GlassesStatus, onOpenGlasses: () -> Unit, onOpenEnroll: () -> Unit, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val deviceId = remember { EventMeta.deviceId(context) }
  var question by remember { mutableStateOf("") }
  var typing by remember { mutableStateOf(false) }
  var phase by remember { mutableStateOf(Phase.Idle) }
  var answer by remember { mutableStateOf<QueryClient.Answer?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var photo by remember { mutableStateOf<ImageBitmap?>(null) }
  /** 보여 줄 사진이 있다 (불러오는 중 포함). 사진 자리를 미리 잡아 둔다 */
  var expectPhoto by remember { mutableStateOf(false) }
  /** 지금 보여 주는 것: -1 = 서버 답, 0.. = answer.others의 몇 번째 후보, others.size = 후보를 다 봄 */
  var shownOther by remember { mutableStateOf(-1) }
  var shownText by remember { mutableStateOf<String?>(null) }
  var shownBox by remember { mutableStateOf<FloatArray?>(null) }
  val busy = phase == Phase.Listening || phase == Phase.Thinking
  val tts = remember { TextToSpeech(context) {} }
  val glassesMic = remember { AudioInputHandler(context) }
  DisposableEffect(Unit) {
    onDispose {
      tts.shutdown()
      glassesMic.cleanup()
    }
  }

  fun say(text: String) {
    shownText = text
    tts.language = Locale.KOREAN
    tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "answer")
  }

  fun show(img: QueryClient.Image?) {
    photo = null
    shownBox = img?.boxNorm
    expectPhoto = img != null
    if (img == null) return
    scope.launch {
      photo =
          withContext(Dispatchers.IO) {
            runCatching { QueryClient.loadImage(img.url)?.asImageBitmap() }
                .onFailure { Log.w(TAG, "image ${img.url} failed: ${it.message}") }
                .getOrNull()
          }
      if (photo == null) expectPhoto = false
    }
  }

  /** 지금 보여 주는 기록이 내 것이 아니다: 서버에 알리고 다음 후보로 */
  fun notMine() {
    val a = answer ?: return
    val other = a.others.getOrNull(shownOther)
    val objectId = other?.objectId ?: a.objectId
    val eventId = other?.eventId ?: a.eventId
    val candidate = a.candidateId
    if (candidate != null && objectId != null && objectId != candidate) {
      scope.launch(Dispatchers.IO) {
        runCatching { QueryClient.confirmNotMine(objectId, candidate, eventId) }
            .onSuccess { Log.i(TAG, "not mine: object $objectId != candidate $candidate (event $eventId)") }
            .onFailure { Log.w(TAG, "confirm not mine failed: ${it.message}") }
      }
    }
    val next = shownOther + 1
    val o = a.others.getOrNull(next)
    Log.i(TAG, "not mine -> other ${next + 1}/${a.others.size}")
    phase = Phase.Answer
    if (o == null) {
      shownOther = a.others.size
      say("다른 기록이 더 없어요.")
      show(null)
      return
    }
    shownOther = next
    say(o.speech)
    show(o.image)
  }

  fun ask(q: String) {
    if (q.isBlank() || phase == Phase.Thinking) return
    if (answer != null && QueryClient.isNotMine(q)) {
      notMine()
      return
    }
    question = q
    phase = Phase.Thinking
    error = null
    scope.launch {
      val t0 = System.currentTimeMillis()
      withContext(Dispatchers.IO) { runCatching { QueryClient.ask(q, deviceId) } }
          .onSuccess { a ->
            Log.i(TAG, "ask '$q' -> ${a.result} in ${System.currentTimeMillis() - t0}ms: ${a.speech}")
            answer = a
            shownOther = -1
            phase = Phase.Answer
            say(a.speech)
            show(a.image)
          }
          .onFailure {
            Log.w(TAG, "ask '$q' failed: ${it.message}")
            error = "서버에 연결하지 못했어요. Tailscale이 켜져 있는지 확인해 주세요.\n(${it.message})"
            phase = Phase.Error
          }
    }
  }

  /** 안경 마이크로 한 마디 듣고 글자로 바꿔 ask()로 묻는다 */
  fun voiceAsk() {
    if (busy) return
    tts.stop()
    phase = Phase.Listening
    error = null
    scope.launch {
      val t0 = System.currentTimeMillis()
      val onGlasses = glassesMic.prepare() // SCO 연결. 실패하면 폰 마이크로 듣는다
      val tRouted = System.currentTimeMillis()
      if (onGlasses) beep()
      val text =
          try {
            listenOnce(context)
          } catch (e: Exception) {
            error = e.message
            null
          } finally {
            glassesMic.cleanup() // SCO를 바로 놓아 영상 대역과 TTS 출력(A2DP)을 되돌린다
          }
      Log.i(
          TAG,
          "voice mic=${if (onGlasses) "glasses" else "phone"} route ${tRouted - t0}ms " +
              "listen ${System.currentTimeMillis() - tRouted}ms -> '$text'",
      )
      if (text != null) {
        phase = Phase.Idle
        ask(text)
      } else {
        phase = Phase.Error
      }
    }
  }

  val micPermission =
      rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) voiceAsk()
        else {
          error = "마이크 권한이 있어야 말로 물어볼 수 있어요."
          phase = Phase.Error
        }
      }

  fun onMic() {
    typing = false
    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) voiceAsk()
    else micPermission.launch(Manifest.permission.RECORD_AUDIO)
  }

  Column(
      modifier
          .fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .statusBarsPadding()
          .navigationBarsPadding()
          .imePadding(),
  ) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Edge).padding(top = 14.dp).height(40.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("어디뒀지", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
      TextButton(onClick = onOpenEnroll) { Text("내 물건") }
      // 기록 중이면 할 일이 없으니 작게, 아니면 아래 배너로 켜는 버튼을 보여 준다
      if (glasses.recording) GlassesPill(glasses, onOpenGlasses)
    }
    if (!glasses.recording) GlassesBanner(glasses, onOpenGlasses)

    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 20.dp)) {
      if (!QueryClient.configured) {
        Notice("서버 주소가 설정되지 않았어요", "android/local.properties의 event_server_url을 넣고 다시 빌드해 주세요.")
        return@Column
      }
      AnimatedContent(
          targetState = phase,
          transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(120)) },
          label = "phase",
      ) { p ->
        when (p) {
          Phase.Idle -> Welcome(onSuggestion = { ask(it) })
          Phase.Listening -> Status("듣고 있어요", "찾을 물건을 말해 주세요")
          Phase.Thinking -> Status("찾는 중…", "“$question”")
          Phase.Error -> Notice("다시 해 볼까요?", error ?: "알 수 없는 오류")
          Phase.Answer ->
              answer?.let { a ->
                AnswerCard(
                    question = question,
                    answer = a,
                    shownOther = shownOther,
                    text = shownText ?: a.speech,
                    expectPhoto = expectPhoto,
                    photo = photo,
                    box = shownBox,
                    onReplay = { shownText?.let(::say) },
                    onNotMine = { notMine() },
                )
              }
        }
      }
    }

    BottomBar(
        typing = typing,
        question = question,
        busy = busy,
        listening = phase == Phase.Listening,
        onQuestionChange = { question = it },
        onToggleTyping = { typing = !typing },
        onSend = {
          ask(question)
          typing = false
        },
        onMic = ::onMic,
    )
  }
}

/** 화면 좌우 여백. 답 사진만 이 여백 없이 화면 폭을 다 쓴다 */
private val Edge = 20.dp

@Composable
private fun GlassesPill(s: GlassesStatus, onOpen: () -> Unit) {
  Surface(
      onClick = onOpen,
      shape = RoundedCornerShape(50),
      color = MaterialTheme.colorScheme.surface,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
      modifier = Modifier.semantics { contentDescription = "${s.title}. ${s.action} 열기" },
  ) {
    Row(Modifier.padding(start = 6.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      StatusDot(true)
      Text(s.title, style = MaterialTheme.typography.labelMedium)
    }
  }
}

@Composable
private fun GlassesBanner(s: GlassesStatus, onOpen: () -> Unit) {
  Surface(
      shape = RoundedCornerShape(16.dp),
      color = MaterialTheme.colorScheme.surface,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
      modifier = Modifier.padding(horizontal = Edge).padding(top = 10.dp),
  ) {
    Row(Modifier.padding(start = 10.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      StatusDot(false)
      Spacer(Modifier.width(4.dp))
      Column(Modifier.weight(1f)) {
        Text(s.title, style = MaterialTheme.typography.titleMedium)
        Text(s.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Spacer(Modifier.width(8.dp))
      Button(onClick = onOpen, contentPadding = ButtonDefaults.TextButtonContentPadding) {
        Text(s.action, Modifier.padding(horizontal = 8.dp))
      }
    }
  }
}

@Composable
private fun StatusDot(on: Boolean) {
  val pulse by
      rememberInfiniteTransition(label = "dot")
          .animateFloat(1f, 2.2f, infiniteRepeatable(tween(1200), RepeatMode.Restart), label = "dot")
  Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
    if (on) Box(Modifier.size(9.dp).scale(pulse).clip(CircleShape).background(FindColor.Marigold.copy(alpha = (2.2f - pulse) / 1.2f * 0.5f)))
    Box(Modifier.size(9.dp).clip(CircleShape).background(if (on) FindColor.Marigold else FindColor.InkSoft.copy(alpha = 0.45f)))
  }
}

@Composable
private fun Welcome(onSuggestion: (String) -> Unit) {
  Column(Modifier.padding(horizontal = Edge)) {
    Spacer(Modifier.height(24.dp))
    Text("무엇을\n찾고 있나요?", style = MaterialTheme.typography.displaySmall)
    Spacer(Modifier.height(10.dp))
    Text(
        "마이크를 누르고 물어보세요. 안경이 물건을 내려놓는 걸 본 곳을 사진과 함께 알려 드려요.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(20.dp))
    SUGGESTIONS.forEachIndexed { i, s ->
      if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline)
      Row(
          Modifier.fillMaxWidth().clickable { onSuggestion(s) }.padding(vertical = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(s, style = MaterialTheme.typography.bodyLarge)
      }
    }
  }
}

@Composable
private fun Status(title: String, detail: String) {
  Column(Modifier.fillMaxWidth().padding(horizontal = Edge).padding(top = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(title, style = MaterialTheme.typography.displaySmall)
    Spacer(Modifier.height(8.dp))
    Text(detail, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun Notice(title: String, detail: String) {
  Surface(
      shape = RoundedCornerShape(16.dp),
      color = MaterialTheme.colorScheme.surface,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
      modifier = Modifier.padding(horizontal = Edge),
  ) {
    Row(Modifier.fillMaxWidth().padding(20.dp)) {
      Icon(Icons.Filled.SearchOff, contentDescription = null)
      Spacer(Modifier.width(12.dp))
      Column {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

/** 서버 result → (배지 글자, 글자색, 바탕색). 확실히 찾았을 때만 초점색(메리골드) */
private fun badge(result: String): Triple<String, Color, Color> =
    when (result) {
      "found" -> Triple("찾았어요", FindColor.Ink, FindColor.Marigold)
      "provisional" -> Triple("아마 여기예요", FindColor.Maybe, FindColor.MaybeSoft)
      "lost_track" -> Triple("놓친 뒤로 못 봤어요", FindColor.Maybe, FindColor.MaybeSoft)
      "no_record" -> Triple("기록이 없어요", FindColor.InkSoft, FindColor.MissingSoft)
      "unknown_object" -> Triple("모르는 물건이에요", FindColor.InkSoft, FindColor.MissingSoft)
      else -> Triple(result, FindColor.InkSoft, FindColor.MissingSoft)
    }

@Composable
private fun Badge(label: String, fg: Color, bg: Color, modifier: Modifier = Modifier) {
  Text(
      label,
      modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 12.dp, vertical = 5.dp),
      color = fg,
      style = MaterialTheme.typography.labelMedium,
  )
}

@Composable
private fun AnswerCard(
    question: String,
    answer: QueryClient.Answer,
    shownOther: Int,
    text: String,
    expectPhoto: Boolean,
    photo: ImageBitmap?,
    box: FloatArray?,
    onReplay: () -> Unit,
    onNotMine: () -> Unit,
) {
  val (label, fg, bg) =
      when {
        shownOther < 0 -> badge(answer.result)
        shownOther < answer.others.size ->
            Triple("다른 후보 ${shownOther + 1}/${answer.others.size}", FindColor.Maybe, FindColor.MaybeSoft)
        else -> Triple("후보를 다 봤어요", FindColor.InkSoft, FindColor.MissingSoft)
      }
  // 보여 주는 기록이 있을 때만 "내 거 아니야"가 뜻이 있다
  val showsRecord =
      if (shownOther < 0) answer.result in setOf("found", "provisional", "lost_track") else shownOther < answer.others.size
  // 답 글자를 사진보다 먼저 둬서 사진이 커도 답은 첫 화면에 보이게 한다
  Column {
    Text("“$question”", Modifier.padding(horizontal = Edge), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    // 서버 답은 여러 문장일 때가 많다. 첫 문장(어디·언제)만 크게, 나머지는 보조 글씨로
    val cut = text.indexOf(". ")
    Text(if (cut > 0) text.take(cut + 1) else text, Modifier.padding(horizontal = Edge), style = MaterialTheme.typography.headlineSmall)
    if (cut > 0) {
      Spacer(Modifier.height(6.dp))
      Text(
          text.drop(cut + 2),
          Modifier.padding(horizontal = Edge),
          style = MaterialTheme.typography.bodyLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Spacer(Modifier.height(16.dp))
    if (expectPhoto) {
      // 사진이 오기 전에도 자리를 잡아 둔다. 세로 사진은 물건이 가운데 오게 4:3 가로로 잘라 버튼까지 한 화면에 들어오게 한다
      val ratio = photo?.let { max(it.width.toFloat() / it.height, 4f / 3f) } ?: (4f / 3f)
      Box(Modifier.fillMaxWidth().aspectRatio(ratio).background(FindColor.MissingSoft)) {
        if (photo != null) FocusPhoto(photo, box, Modifier.fillMaxSize())
        Badge(label, fg, bg, Modifier.align(Alignment.BottomStart).padding(12.dp))
      }
    } else {
      Badge(label, fg, bg, Modifier.padding(horizontal = Edge))
    }
    Spacer(Modifier.height(16.dp))
    Row(Modifier.padding(horizontal = Edge), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      OutlinedButton(
          onClick = onReplay,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface),
          modifier = Modifier.weight(1f).height(48.dp),
      ) {
        Icon(Icons.Filled.Replay, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("다시 듣기")
      }
      if (showsRecord) Button(onClick = onNotMine, modifier = Modifier.weight(1f).height(48.dp)) { Text("내 거 아니야") }
      else Spacer(Modifier.weight(1f))
    }
  }
}

/**
 * 내려놓은 순간 사진. 물건(box)이 가운데 오게 잘라 그리고, 초점 브래킷이 바깥에서 물건으로 좁혀 들어오며 잠긴다.
 * box는 원본 사진 기준 0..1 (x1, y1, x2, y2).
 */
@Composable
private fun FocusPhoto(bmp: ImageBitmap, box: FloatArray?, modifier: Modifier = Modifier) {
  val lock = remember { Animatable(0f) }
  LaunchedEffect(bmp) {
    lock.snapTo(0f)
    lock.animateTo(1f, tween(480, easing = FastOutSlowInEasing))
  }
  Canvas(modifier.semantics { contentDescription = "내려놓은 순간 사진" }) {
    if (size.minDimension <= 0f) return@Canvas
    val iw = bmp.width.toFloat()
    val ih = bmp.height.toFloat()
    val s = max(size.width / iw, size.height / ih)
    val cw = size.width / s // 화면에 보일 원본 영역
    val ch = size.height / s
    val cx = box?.let { (it[0] + it[2]) / 2 * iw } ?: (iw / 2)
    val cy = box?.let { (it[1] + it[3]) / 2 * ih } ?: (ih / 2)
    val left = (cx - cw / 2).coerceIn(0f, (iw - cw).coerceAtLeast(0f))
    val top = (cy - ch / 2).coerceIn(0f, (ih - ch).coerceAtLeast(0f))
    drawImage(
        bmp,
        srcOffset = IntOffset(left.toInt(), top.toInt()),
        srcSize = IntSize(cw.toInt(), ch.toInt()),
        dstSize = IntSize(size.width.toInt(), size.height.toInt()),
        filterQuality = FilterQuality.Medium,
    )
    if (box == null) return@Canvas
    val p = lock.value
    val out = (1f - p) * 28.dp.toPx() // 잠기기 전에는 바깥으로 벌어져 있다
    val x1 = (box[0] * iw - left) * s - out
    val y1 = (box[1] * ih - top) * s - out
    val x2 = (box[2] * iw - left) * s + out
    val y2 = (box[3] * ih - top) * s + out
    val len = min(22.dp.toPx(), min(x2 - x1, y2 - y1) * 0.35f)
    fun corner(x: Float, y: Float, dx: Float, dy: Float, color: Color, w: Float) {
      drawLine(color, Offset(x, y), Offset(x + dx * len, y), w, StrokeCap.Square)
      drawLine(color, Offset(x, y), Offset(x, y + dy * len), w, StrokeCap.Square)
    }
    for ((color, w) in listOf(Color.Black.copy(alpha = 0.35f * p) to 7.dp.toPx(), FindColor.Marigold.copy(alpha = p) to 3.5.dp.toPx())) {
      corner(x1, y1, 1f, 1f, color, w)
      corner(x2, y1, -1f, 1f, color, w)
      corner(x1, y2, 1f, -1f, color, w)
      corner(x2, y2, -1f, -1f, color, w)
    }
  }
}

@Composable
private fun BottomBar(
    typing: Boolean,
    question: String,
    busy: Boolean,
    listening: Boolean,
    onQuestionChange: (String) -> Unit,
    onToggleTyping: () -> Unit,
    onSend: () -> Unit,
    onMic: () -> Unit,
) {
  Column(
      Modifier.fillMaxWidth().padding(horizontal = Edge).padding(bottom = 12.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    AnimatedVisibility(visible = typing) {
      OutlinedTextField(
          value = question,
          onValueChange = onQuestionChange,
          placeholder = { Text("내 지갑 어디 있어?") },
          singleLine = true,
          shape = RoundedCornerShape(50),
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
          keyboardActions = KeyboardActions(onSend = { onSend() }),
          trailingIcon = {
            IconButton(onClick = onSend, enabled = !busy && question.isNotBlank()) {
              Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "묻기")
            }
          },
          colors =
              OutlinedTextFieldDefaults.colors(
                  unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                  focusedContainerColor = MaterialTheme.colorScheme.surface,
              ),
          modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
      )
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
      IconButton(onClick = onToggleTyping, modifier = Modifier.align(Alignment.CenterStart).size(52.dp)) {
        Icon(Icons.Filled.Keyboard, contentDescription = "글자로 묻기", tint = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      MicButton(listening = listening, enabled = !busy, onClick = onMic)
    }
    Text(
        if (listening) "듣고 있어요" else "눌러서 말하기",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

@Composable
private fun MicButton(listening: Boolean, enabled: Boolean, onClick: () -> Unit) {
  val ring by
      rememberInfiniteTransition(label = "mic")
          .animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "ring")
  Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
    if (listening) {
      // 퍼져 나가는 물결 두 겹
      for (offset in listOf(0f, 0.5f)) {
        val p = (ring + offset) % 1f
        Box(Modifier.size(80.dp).scale(1f + p * 0.5f).clip(CircleShape).background(FindColor.Marigold.copy(alpha = (1f - p) * 0.4f)))
      }
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        contentPadding = ButtonDefaults.TextButtonContentPadding,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = FindColor.Marigold,
                contentColor = FindColor.Ink,
                disabledContainerColor = FindColor.Marigold.copy(alpha = if (listening) 1f else 0.5f),
                disabledContentColor = FindColor.Ink,
            ),
        modifier = Modifier.size(80.dp).semantics { contentDescription = "말로 묻기" },
    ) {
      if (!enabled && !listening) CircularProgressIndicator(Modifier.size(28.dp), color = FindColor.Ink, strokeWidth = 3.dp)
      else Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(36.dp))
    }
  }
}

/** 듣기 시작 알림음 (통화 경로라 안경 스피커로 나온다) */
private suspend fun beep() {
  val tone = runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 80) }.getOrNull() ?: return
  tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
  delay(250)
  tone.release()
}

/** 안드로이드 음성 인식으로 한 마디(한국어)를 듣는다. 말이 끝나면 인식기가 알아서 멈춘다. 메인 스레드에서 부른다 */
private suspend fun listenOnce(context: Context): String {
  if (!SpeechRecognizer.isRecognitionAvailable(context)) throw IOException("이 폰에서 음성 인식을 쓸 수 없어요")
  val sr = SpeechRecognizer.createSpeechRecognizer(context)
  try {
    return suspendCancellableCoroutine { cont ->
      sr.setRecognitionListener(
          object : RecognitionListener {
            override fun onResults(results: Bundle?) {
              val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
              if (!cont.isActive) return
              if (text.isNullOrBlank()) cont.resumeWithException(IOException("잘 못 알아들었어요. 다시 말해 주세요."))
              else cont.resume(text)
            }

            override fun onError(code: Int) {
              if (!cont.isActive) return
              val msg =
                  when (code) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "잘 못 알아들었어요. 다시 말해 주세요."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "말소리가 들리지 않았어요. 마이크를 누르고 바로 말해 주세요."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "마이크 권한이 필요해요."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "음성 인식이 인터넷에 연결하지 못했어요."
                    else -> "음성 인식 오류가 났어요 ($code)."
                  }
              cont.resumeWithException(IOException(msg))
            }

            override fun onReadyForSpeech(params: Bundle?) {}

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {}

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {}

            override fun onPartialResults(partialResults: Bundle?) {}

            override fun onEvent(eventType: Int, params: Bundle?) {}
          })
      sr.startListening(
          Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
              .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
              .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR"))
    }
  } finally {
    sr.destroy()
  }
}
