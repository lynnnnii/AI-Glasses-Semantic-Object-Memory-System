// FindScreen - 물건 찾기: 질문을 서버(QueryClient)에 묻고, 답을 읽어 주고, 근거 사진을 보여준다.
//
// 질문: 글자, 또는 "말로 묻기" 버튼 → 안경 마이크(블루투스 SCO, 없으면 폰 마이크) → 안드로이드 음성 인식(한국어).
//   안경 마이크는 카메라 영상과 블루투스 대역을 나눠 쓰므로 한 마디 듣고 바로 놓아준다.
// "내 거 아니야"(버튼, 또는 "이거 내 거 아닌데" 같은 말): 서버가 같이 준 다른 후보를 하나씩 보여 주고 읽어 준다.
//   확정 안 된 답(등록 물건 후보가 있음)이면 서버에 "아니다"를 알려 다음 답에 반영되게 한다.
// 답: 화면 표시 + TextToSpeech (안경이 블루투스 오디오로 연결돼 있으면 안경 스피커로 들린다).
// 사진: 서버가 준 box_norm으로 물건 위치를 그린다 (서버 문서: 사진에 박스를 그려 보내지 말고 앱이 그림).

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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.meta.wearable.dat.externalsampleapps.cameraaccess.stream.AudioInputHandler
import com.meta.wearable.dat.externalsampleapps.cameraaccess.upload.EventMeta
import com.meta.wearable.dat.externalsampleapps.cameraaccess.upload.QueryClient
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val TAG = "Query"

@Composable
fun FindScreen(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val deviceId = remember { EventMeta.deviceId(context) }
  var question by remember { mutableStateOf("") }
  var answer by remember { mutableStateOf<QueryClient.Answer?>(null) }
  var error by remember { mutableStateOf<String?>(null) }
  var photo by remember { mutableStateOf<ImageBitmap?>(null) }
  /** 지금 보여 주는 것: -1 = 서버 답, 0.. = answer.others의 몇 번째 후보 */
  var shownOther by remember { mutableStateOf(-1) }
  var shownText by remember { mutableStateOf<String?>(null) }
  var shownBox by remember { mutableStateOf<FloatArray?>(null) }
  var busy by remember { mutableStateOf(false) }
  var listening by remember { mutableStateOf(false) }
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
    if (img == null) return
    scope.launch {
      photo =
          withContext(Dispatchers.IO) {
            runCatching { QueryClient.loadImage(img.url)?.asImageBitmap() }
                .onFailure { Log.w(TAG, "image ${img.url} failed: ${it.message}") }
                .getOrNull()
          }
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
    if (o == null) {
      say("다른 기록이 더 없어요.")
      photo = null
      return
    }
    shownOther = next
    say(o.speech)
    show(o.image)
  }

  fun ask(q: String) {
    if (q.isBlank() || busy) return
    if (answer != null && QueryClient.isNotMine(q)) {
      notMine()
      return
    }
    busy = true
    answer = null
    error = null
    photo = null
    shownText = null
    scope.launch {
      val t0 = System.currentTimeMillis()
      withContext(Dispatchers.IO) { runCatching { QueryClient.ask(q, deviceId) } }
          .onSuccess { a ->
            Log.i(TAG, "ask '$q' -> ${a.result} in ${System.currentTimeMillis() - t0}ms: ${a.speech}")
            answer = a
            shownOther = -1
            say(a.speech)
            show(a.image)
          }
          .onFailure {
            Log.w(TAG, "ask '$q' failed: ${it.message}")
            error = "서버에 묻지 못했어요: ${it.message}"
          }
      busy = false
    }
  }

  /** 안경 마이크로 한 마디 듣고 글자로 바꿔 ask()로 묻는다 */
  fun voiceAsk() {
    if (busy) return
    busy = true
    listening = true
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
            listening = false
          }
      Log.i(
          TAG,
          "voice mic=${if (onGlasses) "glasses" else "phone"} route ${tRouted - t0}ms " +
              "listen ${System.currentTimeMillis() - tRouted}ms -> '$text'",
      )
      busy = false
      if (text != null) {
        question = text
        ask(text)
      }
    }
  }

  val micPermission =
      rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) voiceAsk() else error = "마이크 권한이 필요해요"
      }

  Column(
      modifier = modifier.padding(16.dp).verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text("물건 찾기", style = MaterialTheme.typography.titleLarge)
    if (!QueryClient.configured) {
      Text("서버 주소가 없어요. android/local.properties의 event_server_url을 넣고 다시 빌드하세요.")
      return@Column
    }
    OutlinedTextField(
        value = question,
        onValueChange = { question = it },
        placeholder = { Text("내 지갑 어디 있어?") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Button(onClick = { ask(question) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("글자로 묻기") }
    Button(
        onClick = {
          if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            voiceAsk()
          } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
          }
        },
        enabled = !busy,
        modifier = Modifier.fillMaxWidth(),
    ) {
      Text("말로 묻기 (안경 마이크)")
    }
    if (listening) Text("듣고 있어요… 말해 주세요")
    if (busy) CircularProgressIndicator()
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    answer?.let { a ->
      shownText?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
      Text(
          if (shownOther < 0) "${a.result} · 다른 후보 ${a.others.size}개" else "다른 후보 ${shownOther + 1}/${a.others.size}",
          style = MaterialTheme.typography.labelSmall,
      )
      Button(onClick = { notMine() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Text("내 거 아니야 (다른 사진)")
      }
    }
    photo?.let { bmp ->
      val box = shownBox
      Box(Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height)) {
        Image(bmp, contentDescription = "놓은 순간 사진", contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
        if (box != null) {
          Canvas(Modifier.fillMaxSize()) {
            drawRect(
                color = Color.Yellow,
                topLeft = Offset(box[0] * size.width, box[1] * size.height),
                size = Size((box[2] - box[0]) * size.width, (box[3] - box[1]) * size.height),
                style = Stroke(width = 3.dp.toPx()),
            )
          }
        }
      }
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
              if (text.isNullOrBlank()) cont.resumeWithException(IOException("못 알아들었어요. 다시 말해 주세요"))
              else cont.resume(text)
            }

            override fun onError(code: Int) {
              if (!cont.isActive) return
              val msg =
                  when (code) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "못 알아들었어요. 다시 말해 주세요"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "말소리가 들리지 않았어요"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "마이크 권한이 필요해요"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "음성 인식 네트워크 오류"
                    else -> "음성 인식 오류 ($code)"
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
