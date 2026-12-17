/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 */

// CameraAccessScaffold - DAT Application Navigation Orchestrator
//
// This scaffold demonstrates a typical DAT application navigation pattern based on device
// registration state from the DAT API.
//
// DAT State-Based Navigation:
// - HomeScreen: When NOT registered (uiState.isRegistered = false) Shows initial registration UI
//   calling Wearables.startRegistration()
// - CameraScreen: When registered (uiState.isRegistered = true) Shows the full-bleed camera screen
//   that walks the SDK lifecycle: start session, start preview, capture/record, stop, end session.
//
// 이 앱에서는 물건 찾기(FindScreen)가 메인 화면이다. 안경 연결(HomeScreen)과 카메라 미리보기(CameraScreen)는
// 찾기 화면 위쪽 안경 카드의 버튼으로 여는 보조 화면이고, 뒤로 가기나 "물건 찾기" 버튼으로 닫는다.
// 미리보기를 닫아도 기록(탐지·전송)은 CameraViewModel(액티비티 범위)에서 계속 돈다.
// 내 물건 등록(EnrollScreen)은 찾기 화면 위쪽 "내 물건" 버튼으로 연다.
//
// The scaffold also provides a debug menu (in DEBUG builds) that gives access to
// MockDeviceKitScreen for testing DAT functionality without physical devices.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.externalsampleapps.cameraaccess.BuildConfig
import com.meta.wearable.dat.externalsampleapps.cameraaccess.R
import com.meta.wearable.dat.externalsampleapps.cameraaccess.camera.CameraUiState
import com.meta.wearable.dat.externalsampleapps.cameraaccess.camera.CameraViewModel
import com.meta.wearable.dat.externalsampleapps.cameraaccess.wearables.WearablesViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraAccessScaffold(
    viewModel: WearablesViewModel,
    onRequestWearablesPermission: suspend (Permission) -> PermissionStatus,
    onRequestRecordAudioPermission: suspend () -> Boolean,
    modifier: Modifier = Modifier,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val snackbarHostState = remember { SnackbarHostState() }
  val bottomSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  var showGlasses by remember { mutableStateOf(false) }
  var showEnroll by remember { mutableStateOf(false) }
  val activity = LocalActivity.current
  // CameraScreen과 같은 인스턴스 (액티비티 범위). 연결된 뒤에만 만든다
  val cameraViewModel: CameraViewModel? =
      if (uiState.isRegistered)
          viewModel(
              factory =
                  CameraViewModel.Factory(
                      application = (activity as ComponentActivity).application,
                      wearablesViewModel = viewModel,
                  ),
          )
      else null
  val cameraUi = cameraViewModel?.uiState?.collectAsStateWithLifecycle()?.value
  val status = glassesStatus(uiState.isRegistered, uiState.hasActiveDevice, cameraUi)

  BackHandler(enabled = showGlasses) { showGlasses = false }
  BackHandler(enabled = showEnroll) { showEnroll = false }
  // 찾기 화면은 밝은 바탕이라 상태 표시줄 아이콘을 어둡게, 카메라 화면에서는 밝게
  val lightBars = !(showGlasses && uiState.isRegistered)
  LaunchedEffect(lightBars) {
    activity?.window?.let { w ->
      w.isNavigationBarContrastEnforced = false // 3버튼 내비게이션 바에 흰 막을 깔지 않는다
      WindowCompat.getInsetsController(w, w.decorView).apply {
        isAppearanceLightStatusBars = lightBars
        isAppearanceLightNavigationBars = lightBars
      }
    }
  }

  // Observe recent errors and show snackbar
  LaunchedEffect(uiState.recentError?.id) {
    uiState.recentError?.let { error ->
      snackbarHostState.showSnackbar(error.message)
      viewModel.clearRecentError(error.id)
    }
  }

  FindTheme {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
      Box(modifier = Modifier.fillMaxSize()) {
        FindScreen(glasses = status, onOpenGlasses = { showGlasses = true }, onOpenEnroll = { showEnroll = true })

        // Surface가 터치를 막아 아래 찾기 화면으로 넘어가지 않게 한다
        if (showEnroll) {
          Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            EnrollScreen(onClose = { showEnroll = false })
          }
        }

        if (showGlasses) {
          Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
              if (cameraViewModel != null) {
                CameraScreen(
                    wearablesViewModel = viewModel,
                    onRequestWearablesPermission = onRequestWearablesPermission,
                    onRequestRecordAudioPermission = onRequestRecordAudioPermission,
                    cameraViewModel = cameraViewModel,
                )
              } else {
                HomeScreen(viewModel = viewModel)
              }
              Surface(
                  onClick = { showGlasses = false },
                  shape = RoundedCornerShape(50),
                  color = Color.Black.copy(alpha = 0.55f),
                  contentColor = Color.White,
                  modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 14.dp),
              ) {
                Row(Modifier.padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                  Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.width(6.dp))
                  Text("물건 찾기")
                }
              }
            }
          }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier =
                Modifier.align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 32.dp),
            snackbar = { data ->
              Snackbar(
                  shape = RoundedCornerShape(24.dp),
                  containerColor = MaterialTheme.colorScheme.errorContainer,
                  contentColor = MaterialTheme.colorScheme.onErrorContainer,
              ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                  Icon(
                      imageVector = Icons.Default.Error,
                      contentDescription = stringResource(R.string.scaffold_error_icon_description),
                      tint = MaterialTheme.colorScheme.error,
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(data.visuals.message)
                }
              }
            },
        )

        if (BuildConfig.DEBUG && showGlasses) {
          FloatingActionButton(
              onClick = { viewModel.showDebugMenu() },
              modifier = Modifier.align(Alignment.CenterEnd),
              containerColor = FindColor.Ink,
              contentColor = FindColor.Fog,
          ) {
            Icon(
                Icons.Default.BugReport,
                contentDescription = stringResource(R.string.debug_menu_description),
            )
          }

          if (uiState.isDebugMenuVisible) {
            ModalBottomSheet(
                onDismissRequest = { viewModel.hideDebugMenu() },
                sheetState = bottomSheetState,
                modifier = Modifier.fillMaxSize(),
            ) {
              MockDeviceKitScreen(modifier = Modifier.fillMaxSize())
            }
          }
        }
      }
    }
  }
}

/** 찾기 화면 위쪽 안경 카드 문구 */
private fun glassesStatus(registered: Boolean, hasDevice: Boolean, cam: CameraUiState?): GlassesStatus =
    when {
      !registered || cam == null -> GlassesStatus("안경 연결 안 됨", "연결해야 물건 놓는 곳을 기억해요", "연결", false)
      cam.isStreaming -> GlassesStatus("기록 중", "물건을 내려놓으면 자동으로 기억해요", "미리보기", true)
      cam.isPaused -> GlassesStatus("잠시 멈춤", "안경을 한 번 터치하면 다시 기록해요", "열기", false)
      !hasDevice -> GlassesStatus("안경을 찾는 중", "안경을 켜고 폰 가까이 두세요", "열기", false)
      else -> GlassesStatus("기록 꺼짐", "켜야 물건 놓는 곳을 기억해요", "기록 켜기", false)
    }
