package com.jay.fxi.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * FXi 다크 테마 전용 색상 스킴
 * iOS 앱과 동일하게 다크 모드만 지원
 */
private val FXiDarkColorScheme = darkColorScheme(
    primary = Primary,
    onPrimary = OnPrimary,
    primaryContainer = PrimaryContainer,
    onPrimaryContainer = OnPrimaryContainer,
    secondary = Secondary,
    onSecondary = OnSecondary,
    secondaryContainer = SecondaryContainer,
    onSecondaryContainer = OnSecondaryContainer,
    tertiary = Tertiary,
    onTertiary = OnTertiary,
    tertiaryContainer = TertiaryContainer,
    onTertiaryContainer = OnTertiaryContainer,
    background = Background,
    onBackground = PrimaryText,
    surface = Surface,
    onSurface = OnSurface,
    surfaceVariant = SurfaceVariant,
    onSurfaceVariant = OnSurfaceVariant,
    error = Error,
    onError = OnError,
    errorContainer = ErrorContainer,
    onErrorContainer = OnErrorContainer,
    outline = Outline,
    outlineVariant = OutlineVariant,
    scrim = Scrim
)

/**
 * 시스템 글꼴 배율 상한. 메인 창은 아래 [FXiTheme]의 [LocalDensity]로, 시트·대화상자·메뉴처럼 창을 따로 여는 것은
 * `MainActivity.attachBaseContext`가 activity Context의 배율을 덮어서 같은 값을 받는다(S10-31).
 */
const val FXI_MAX_FONT_SCALE = 1.1f

/**
 * FXi 앱 테마
 * @param darkTheme 다크 테마 여부 (기본값: 항상 다크)
 * @param content 테마가 적용될 컨텐츠
 */
@Composable
fun FXiTheme(
    darkTheme: Boolean = true, // 항상 다크 테마
    content: @Composable () -> Unit
) {
    val colorScheme = FXiDarkColorScheme

    // 시스템 글꼴 크기가 과도하게 커도 레이아웃이 깨지지 않도록 fontScale 상한 적용
    val density = LocalDensity.current
    val cappedDensity = Density(
        density = density.density,
        fontScale = density.fontScale.coerceAtMost(FXI_MAX_FONT_SCALE)
    )

    CompositionLocalProvider(LocalDensity provides cappedDensity) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
