// FindTheme - 앱 전체의 색과 글자 (CameraAccessScaffold가 모든 화면을 감싼다).
//
// "초점 잠금": 안경 렌즈 같은 차가운 안개색 바탕, 남색 글자, 메리골드 노랑 강조.
// 노랑은 카메라 AF 초점 브래킷에서 왔다. 답 사진에서 물건을 잡는 브래킷, 마이크 버튼, 기록 중 표시, 주요 버튼에만 쓴다.
// 노란 바탕 위 글자는 흰색이 아니라 남색(Ink)이어야 읽힌다.
// 카메라 미리보기는 검정 뷰파인더 그대로 두고 주요 버튼만 이 색을 쓴다.

package com.meta.wearable.dat.externalsampleapps.cameraaccess.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object FindColor {
  val Fog = Color(0xFFE9EDF1)
  val Card = Color(0xFFF7F9FB)
  val Ink = Color(0xFF16213A)
  val InkSoft = Color(0xFF5B6478)
  val Line = Color(0xFFD3D9E1)
  val Marigold = Color(0xFFFFB619)
  val MaybeSoft = Color(0xFFFFE9B8)
  val Maybe = Color(0xFF7A5200)
  val MissingSoft = Color(0xFFDDE2E9)
}

private val FindColors =
    lightColorScheme(
        primary = FindColor.Ink,
        onPrimary = FindColor.Fog,
        primaryContainer = FindColor.Marigold,
        onPrimaryContainer = FindColor.Ink,
        secondary = FindColor.Ink,
        secondaryContainer = FindColor.Ink,
        onSecondaryContainer = FindColor.Fog,
        background = FindColor.Fog,
        onBackground = FindColor.Ink,
        surface = FindColor.Card,
        onSurface = FindColor.Ink,
        surfaceVariant = FindColor.MissingSoft,
        onSurfaceVariant = FindColor.InkSoft,
        outline = FindColor.Line,
        error = Color(0xFFB3261E),
    )

// 큰 글자일수록 자간을 좁힌다
private val FindType =
    Typography(
        displaySmall = TextStyle(fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp),
        headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
        titleLarge = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
        titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 25.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
        labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
        labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
    )

@Composable
fun FindTheme(content: @Composable () -> Unit) {
  MaterialTheme(colorScheme = FindColors, typography = FindType, content = content)
}
