// FindScreen - 물건 찾기: 질문을 서버(QueryClient)에 묻고, 답을 읽어 주고, 근거 사진을 보여준다.
//
// 지금은 글자로 묻는다. 안경 마이크 음성 질문은 다음 단계에서 같은 ask()에 붙인다.
// 답: 화면 표시 + TextToSpeech (안경이 블루투스 오디오로 연결돼 있으면 안경 스피커로 들린다).
// 사진: 서버가 준 box_norm으로 물건 위치를 그린다 (서버 문서: 사진에 박스를 그려 보내지 말고 앱이 그림).

package com.meta.wearable.dat.externalsampleapps.cameraaccess.ui

import android.speech.tts.TextToSpeech
import android.util.Log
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
import com.meta.wearable.dat.externalsampleapps.cameraaccess.upload.EventMeta
import com.meta.wearable.dat.externalsampleapps.cameraaccess.upload.QueryClient
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
  var busy by remember { mutableStateOf(false) }
  val tts = remember { TextToSpeech(context) {} }
  DisposableEffect(Unit) { onDispose { tts.shutdown() } }

  fun ask(q: String) {
    if (q.isBlank() || busy) return
    busy = true
    answer = null
    error = null
    photo = null
    scope.launch {
      val t0 = System.currentTimeMillis()
      withContext(Dispatchers.IO) { runCatching { QueryClient.ask(q, deviceId) } }
          .onSuccess { a ->
            Log.i(TAG, "ask '$q' -> ${a.result} in ${System.currentTimeMillis() - t0}ms: ${a.speech}")
            answer = a
            tts.language = Locale.KOREAN
            tts.speak(a.speech, TextToSpeech.QUEUE_FLUSH, null, "answer")
            a.image?.let { img ->
              photo =
                  withContext(Dispatchers.IO) {
                    runCatching { QueryClient.loadImage(img.url)?.asImageBitmap() }
                        .onFailure { Log.w(TAG, "image ${img.url} failed: ${it.message}") }
                        .getOrNull()
                  }
            }
          }
          .onFailure {
            Log.w(TAG, "ask '$q' failed: ${it.message}")
            error = "서버에 묻지 못했어요: ${it.message}"
          }
      busy = false
    }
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
    Button(onClick = { ask(question) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("묻기") }
    if (busy) CircularProgressIndicator()
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    answer?.let {
      Text(it.speech, style = MaterialTheme.typography.bodyLarge)
      Text(it.result, style = MaterialTheme.typography.labelSmall)
    }
    photo?.let { bmp ->
      val box = answer?.image?.boxNorm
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
