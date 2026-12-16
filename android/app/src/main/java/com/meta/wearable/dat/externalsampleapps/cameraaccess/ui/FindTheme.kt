// FindTheme - 물건 찾기(메인) 화면의 색과 글자.
//
// "기억 수첩" 느낌: 따뜻한 종이색 바탕, 먹색 글자, 테라코타 강조(마이크·주요 버튼), 세이지 초록(찾았어요).
// 카메라 미리보기·연결 화면(Meta 샘플 기반)은 그대로 두고 이 화면들만 감싼다.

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
  val Paper = Color(0xFFF6F1E9)
  val Card = Color(0xFFFFFCF7)
  val Ink = Color(0xFF1F1B17)
  val InkSoft = Color(0xFF6B635A)
  val Line = Color(0xFFE6DDD0)
  val Accent = Color(0xFFD9583B)
  val AccentSoft = Color(0xFFF8DED4)
  val Found = Color(0xFF4F7A5B)
  val FoundSoft = Color(0xFFDCE8DD)
  val Maybe = Color(0xFFB07A1E)
  val MaybeSoft = Color(0xFFF5E6C8)
  val Missing = Color(0xFF8A8178)
  val MissingSoft = Color(0xFFECE6DE)
}

private val FindColors =
    lightColorScheme(
        primary = FindColor.Accent,
        onPrimary = Color.White,
        primaryContainer = FindColor.AccentSoft,
        onPrimaryContainer = FindColor.Ink,
        secondary = FindColor.Found,
        secondaryContainer = FindColor.FoundSoft,
        onSecondaryContainer = FindColor.Ink,
        background = FindColor.Paper,
        onBackground = FindColor.Ink,
        surface = FindColor.Card,
        onSurface = FindColor.Ink,
        surfaceVariant = FindColor.MissingSoft,
        onSurfaceVariant = FindColor.InkSoft,
        outline = FindColor.Line,
        error = Color(0xFFB3261E),
    )

private val FindType =
    Typography(
        displaySmall = TextStyle(fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
        headlineSmall = TextStyle(fontSize = 21.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
        titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.3).sp),
        titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold),
        bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 26.sp),
        bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
        labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
        labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
    )

@Composable
fun FindTheme(content: @Composable () -> Unit) {
  MaterialTheme(colorScheme = FindColors, typography = FindType, content = content)
}
