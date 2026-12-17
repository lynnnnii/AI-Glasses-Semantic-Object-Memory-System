// EnrollScreen - 내 물건 등록: 내 지갑·폰을 폰 카메라로 여러 각도에서 찍어 서버(POST /v1/enroll)에 등록한다.
//
// 등록하면 서버가 같은 종류의 새 내려놓음 기록을 이 물건과 먼저 비교해 '내 것'과 '내 것인지 모름'으로 나눈다
//   (비슷한 폰 두 대를 한 물건으로 보던 문제를 줄인다).
// 사진: 폰 기본 카메라 앱(ACTION_IMAGE_CAPTURE)으로 한 장씩 찍는다. 원본은 cache/enroll/에 받고, 긴 변 1600px JPEG로 줄여 올린다
//   (서버 재식별 모델 입력은 이보다 훨씬 작고, 원본 5장은 수십 MB라 Tailscale로 느리다).
//   ImageDecoder는 EXIF 방향을 적용해 디코딩하므로 줄인 사진은 이미 똑바로 선 픽셀이다.
// 박스는 보내지 않는다 (사진 전체 = 물건). 그래서 물건이 화면에 꽉 차게 찍으라고 안내한다.
// 위쪽은 등록한 물건 목록(GET /v1/enroll)과 삭제(DELETE /v1/enroll/{id}).
//   서버는 사용자를 구분하지 않는다: 같은 서버를 쓰는 사람 모두의 등록이 한 목록이다.
// CAMERA 권한을 매니페스트에 선언한 앱은 권한이 없으면 ACTION_IMAGE_CAPTURE가 SecurityException이라 먼저 권한을 받는다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.meta.wearable.dat.externalsampleapps.cameraaccess.upload.QueryClient
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "Enroll"
private const val MIN_SHOTS = 3
private const val MAX_SHOTS = 5
private const val MAX_SIDE = 1600
private val Edge = 20.dp

/** 서버 종류 이름 → 화면 이름. YOLO·서버가 아는 종류는 이 둘뿐이다 */
private val KINDS = listOf("wallet" to "지갑", "smartphone" to "휴대폰")

private fun kindName(cls: String) = KINDS.firstOrNull { it.first == cls }?.second ?: cls

/** 올릴 사진 한 장: 줄인 JPEG 파일과 화면에 보일 작은 그림 */
private class Shot(val file: File, val thumb: ImageBitmap)

@Composable
fun EnrollScreen(onClose: () -> Unit, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val dir = remember { File(context.cacheDir, "enroll").apply { mkdirs() } }
  var items by remember { mutableStateOf<List<QueryClient.Enrolled>?>(null) }
  var listError by remember { mutableStateOf<String?>(null) }
  var cls by remember { mutableStateOf(KINDS[0].first) }
  var alias by remember { mutableStateOf("") }
  val shots = remember { mutableStateListOf<Shot>() }
  var sending by remember { mutableStateOf(false) }
  var message by remember { mutableStateOf<String?>(null) }
  var toDelete by remember { mutableStateOf<QueryClient.Enrolled?>(null) }
  /** 카메라 앱이 지금 쓰고 있는 원본 파일 */
  var pending by remember { mutableStateOf<File?>(null) }
  DisposableEffect(Unit) { onDispose { dir.listFiles()?.forEach { it.delete() } } }

  fun refresh() {
    scope.launch {
      withContext(Dispatchers.IO) { runCatching { QueryClient.listEnrolled() } }
          .onSuccess {
            items = it
            listError = null
          }
          .onFailure { listError = "목록을 불러오지 못했어요. Tailscale이 켜져 있는지 확인해 주세요.\n(${it.message})" }
    }
  }
  LaunchedEffect(Unit) { refresh() }

  val camera =
      rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val raw = pending ?: return@rememberLauncherForActivityResult
        pending = null
        if (!ok) {
          raw.delete()
          return@rememberLauncherForActivityResult
        }
        scope.launch {
          withContext(Dispatchers.IO) { runCatching { shrink(raw, File(dir, "photo_${System.currentTimeMillis()}.jpg")) } }
              .onSuccess { shots += it }
              .onFailure {
                Log.w(TAG, "photo decode failed: ${it.message}")
                message = "사진을 읽지 못했어요. 다시 찍어 주세요."
              }
          raw.delete()
        }
      }

  fun takePhoto() {
    val raw = File(dir, "raw_${System.currentTimeMillis()}.jpg")
    pending = raw
    camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", raw))
  }

  val cameraPermission =
      rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) takePhoto() else message = "카메라 권한이 있어야 사진을 찍을 수 있어요."
      }

  fun onAddPhoto() {
    message = null
    if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) takePhoto()
    else cameraPermission.launch(Manifest.permission.CAMERA)
  }

  fun submit() {
    if (sending || shots.size < MIN_SHOTS) return
    sending = true
    message = null
    val files = shots.map { it.file }
    scope.launch {
      val t0 = System.currentTimeMillis()
      withContext(Dispatchers.IO) { runCatching { QueryClient.enroll(cls, alias, files) } }
          .onSuccess { e ->
            Log.i(TAG, "enrolled #${e.id} ${e.cls} '${e.alias}' ${e.photos} photos in ${System.currentTimeMillis() - t0}ms")
            message = "등록했어요. 이제 비슷한 ${kindName(e.cls)}이 있어도 내 것을 골라 찾아 드려요."
            files.forEach { it.delete() }
            shots.clear()
            alias = ""
            refresh()
          }
          .onFailure {
            Log.w(TAG, "enroll failed: ${it.message}")
            message = "등록하지 못했어요. (${it.message})"
          }
      sending = false
    }
  }

  Column(
      modifier
          .fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .statusBarsPadding()
          .navigationBarsPadding()
          .imePadding(),
  ) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = Edge, top = 14.dp).height(40.dp), verticalAlignment = Alignment.CenterVertically) {
      IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "물건 찾기로 돌아가기") }
      Text("내 물건", style = MaterialTheme.typography.titleLarge)
    }

    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Edge, vertical = 20.dp)) {
      Text("등록한 물건", style = MaterialTheme.typography.titleMedium)
      Spacer(Modifier.height(8.dp))
      val list = items
      when {
        listError != null -> Hint(listError!!)
        list == null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
        list.isEmpty() -> Hint("아직 없어요. 내 지갑이나 폰을 등록하면, 비슷한 물건이 여러 개여도 내 것을 골라 알려 드려요.")
        else ->
            list.forEachIndexed { i, e ->
              if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline)
              EnrolledRow(e, onDelete = { toDelete = e })
            }
      }

      Spacer(Modifier.height(32.dp))
      Text("새로 등록", style = MaterialTheme.typography.headlineSmall)
      Spacer(Modifier.height(12.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((key, name) in KINDS) {
          FilterChip(
              selected = cls == key,
              onClick = { cls = key },
              label = { Text(name) },
              colors =
                  FilterChipDefaults.filterChipColors(
                      selectedContainerColor = FindColor.Ink,
                      selectedLabelColor = FindColor.Fog,
                  ),
          )
        }
      }
      Spacer(Modifier.height(8.dp))
      OutlinedTextField(
          value = alias,
          onValueChange = { alias = it.take(40) },
          label = { Text("별명 (선택)") },
          placeholder = { Text(if (cls == "wallet") "예: 갈색 가죽 지갑" else "예: 검은 케이스 폰") },
          singleLine = true,
          colors =
              OutlinedTextFieldDefaults.colors(
                  unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                  focusedContainerColor = MaterialTheme.colorScheme.surface,
              ),
          modifier = Modifier.fillMaxWidth(),
      )

      Spacer(Modifier.height(20.dp))
      Text("사진 ${shots.size}/$MAX_SHOTS", style = MaterialTheme.typography.titleMedium)
      Spacer(Modifier.height(4.dp))
      Hint("물건이 화면에 꽉 차게, 앞·뒤·옆 여러 각도에서 찍어 주세요. ${MIN_SHOTS}장 이상, ${MAX_SHOTS}장이면 가장 좋아요.")
      Spacer(Modifier.height(12.dp))
      Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        shots.forEach { s ->
          Box(Modifier.size(88.dp)) {
            Image(
                s.thumb,
                contentDescription = "찍은 사진",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
            )
            Surface(
                onClick = {
                  shots.remove(s)
                  s.file.delete()
                },
                enabled = !sending,
                shape = CircleShape,
                color = FindColor.Ink.copy(alpha = 0.7f),
                contentColor = FindColor.Fog,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(24.dp),
            ) {
              Icon(Icons.Filled.Close, contentDescription = "사진 빼기", modifier = Modifier.padding(4.dp))
            }
          }
        }
        if (shots.size < MAX_SHOTS) {
          Surface(
              onClick = ::onAddPhoto,
              enabled = !sending && pending == null,
              shape = RoundedCornerShape(12.dp),
              color = MaterialTheme.colorScheme.surface,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
              modifier = Modifier.size(88.dp),
          ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
              Icon(Icons.Filled.AddAPhoto, contentDescription = null)
              Spacer(Modifier.height(4.dp))
              Text("찍기", style = MaterialTheme.typography.labelMedium)
            }
          }
        }
      }

      message?.let {
        Spacer(Modifier.height(16.dp))
        Text(it, style = MaterialTheme.typography.bodyMedium)
      }
    }

    Button(
        onClick = ::submit,
        enabled = shots.size >= MIN_SHOTS && !sending,
        colors = ButtonDefaults.buttonColors(containerColor = FindColor.Marigold, contentColor = FindColor.Ink),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Edge).padding(bottom = 12.dp).height(52.dp),
    ) {
      if (sending) CircularProgressIndicator(Modifier.size(22.dp), color = FindColor.Ink, strokeWidth = 3.dp)
      else Text(if (shots.size < MIN_SHOTS) "사진을 ${MIN_SHOTS - shots.size}장 더 찍어 주세요" else "등록하기")
    }
  }

  toDelete?.let { e ->
    AlertDialog(
        onDismissRequest = { toDelete = null },
        title = { Text("등록을 지울까요?") },
        text = { Text("${e.alias ?: kindName(e.cls)} 등록을 지워요. 다시 등록하려면 사진을 새로 찍어야 해요.") },
        confirmButton = {
          TextButton(
              onClick = {
                toDelete = null
                scope.launch {
                  withContext(Dispatchers.IO) { runCatching { QueryClient.unenroll(e.id) } }
                      .onSuccess { Log.i(TAG, "unenrolled #${e.id}") }
                      .onFailure { message = "지우지 못했어요. (${it.message})" }
                  refresh()
                }
              }) {
                Text("지우기", color = MaterialTheme.colorScheme.error)
              }
        },
        dismissButton = { TextButton(onClick = { toDelete = null }) { Text("취소") } },
    )
  }
}

@Composable
private fun EnrolledRow(e: QueryClient.Enrolled, onDelete: () -> Unit) {
  Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(
        if (e.cls == "wallet") Icons.Filled.AccountBalanceWallet else Icons.Filled.Smartphone,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.width(14.dp))
    Column(Modifier.weight(1f)) {
      Text(e.alias ?: "내 ${kindName(e.cls)}", style = MaterialTheme.typography.bodyLarge)
      Text("${kindName(e.cls)} · 사진 ${e.photos}장", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "등록 지우기", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
  }
}

@Composable
private fun Hint(text: String) {
  Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** 카메라 원본 → 긴 변 [MAX_SIDE]px JPEG([dst]) + 작은 그림. ImageDecoder가 EXIF 방향을 적용한다 */
private fun shrink(src: File, dst: File): Shot {
  val bmp =
      ImageDecoder.decodeBitmap(ImageDecoder.createSource(src)) { decoder, info, _ ->
        val s = min(1f, MAX_SIDE.toFloat() / max(info.size.width, info.size.height))
        decoder.setTargetSize((info.size.width * s).roundToInt(), (info.size.height * s).roundToInt())
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE // compress·createScaledBitmap용
      }
  dst.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
  val t = 240f / max(bmp.width, bmp.height)
  val thumb = Bitmap.createScaledBitmap(bmp, (bmp.width * t).roundToInt(), (bmp.height * t).roundToInt(), true)
  bmp.recycle()
  return Shot(dst, thumb.asImageBitmap())
}
