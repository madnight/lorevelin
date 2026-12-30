package org.beuke.localreader

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// These are the light and dark design tokens from the first Lorevelin CSS.
private val light =
    lightColorScheme(
        primary = Color(0xFF116E57),
        onPrimary = Color.White,
        background = Color(0xFFF4F7F6),
        onBackground = Color(0xFF142B36),
        surface = Color.White,
        onSurface = Color(0xFF142B36),
        onSurfaceVariant = Color(0xFF597079),
        outline = Color(0xFF597079),
        outlineVariant = Color(0xFFD7E3DF),
        secondaryContainer = Color(0xFFE0F0EA),
        onSecondaryContainer = Color(0xFF142B36),
        surfaceVariant = Color(0xFFE0F0EA),
        error = Color(0xFFA12C3C),
        onError = Color.White,
        surfaceContainer = Color.White,
        surfaceContainerHigh = Color.White,
    )
private val dark =
    darkColorScheme(
        primary = Color(0xFF74E0BD),
        onPrimary = Color(0xFF102D29),
        background = Color(0xFF101E26),
        onBackground = Color(0xFFE5F4F0),
        surface = Color(0xFF182C36),
        onSurface = Color(0xFFE5F4F0),
        onSurfaceVariant = Color(0xFFABC1C3),
        outline = Color(0xFFABC1C3),
        outlineVariant = Color(0xFF34515B),
        secondaryContainer = Color(0xFF23463E),
        onSecondaryContainer = Color(0xFFE5F4F0),
        surfaceVariant = Color(0xFF23463E),
        error = Color(0xFFFFACB6),
        onError = Color(0xFF102D29),
        surfaceContainer = Color(0xFF182C36),
        surfaceContainerHigh = Color(0xFF182C36),
    )
private val baseType = Typography()
private val readerType =
    Typography(
        headlineSmall =
            baseType.headlineSmall.copy(
                fontSize = 24.sp,
                lineHeight = 29.sp,
                fontWeight = FontWeight.Bold,
            ),
        titleLarge =
            baseType.titleLarge.copy(
                fontSize = 21.sp,
                lineHeight = 25.sp,
                fontWeight = FontWeight.Bold,
            ),
        titleMedium =
            baseType.titleMedium.copy(
                fontSize = 18.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.Bold,
            ),
        bodyLarge = baseType.bodyLarge.copy(fontSize = 18.sp, lineHeight = 31.5.sp),
        bodyMedium = baseType.bodyMedium.copy(fontSize = 16.sp, lineHeight = 24.sp),
        bodySmall = baseType.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
        labelLarge = baseType.labelLarge.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
        labelMedium = baseType.labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
    )

/** Apply the original Lorevelin palette and rounded rectangles to native Compose controls. */
@Composable
internal fun LorevelinTheme(darkMode: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkMode) dark else light,
        typography = readerType,
        shapes =
            Shapes(
                extraSmall = RoundedCornerShape(8.dp),
                small = RoundedCornerShape(10.dp),
                medium = RoundedCornerShape(12.dp),
                large = RoundedCornerShape(16.dp),
                extraLarge = RoundedCornerShape(20.dp),
            ),
        content = content,
    )
}
