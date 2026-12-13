package com.evanchubbuck.jobtracker.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.unit.dp
import com.evanchubbuck.jobtracker.R

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF8FD9B5), onPrimary = Color(0xFF063820),
    primaryContainer = Color(0xFF224C3B), onPrimaryContainer = Color(0xFFBDEBD3),
    secondaryContainer = Color(0xFF273E38), onSecondaryContainer = Color(0xFFE4EDF0),
    background = Color(0xFF101A22), onBackground = Color(0xFFE4EDF0),
    surface = Color(0xFF1B2933), onSurface = Color(0xFFE4EDF0),
    surfaceVariant = Color(0xFF283944), onSurfaceVariant = Color(0xFFB5C7CE)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF176B51), onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEEE5), onPrimaryContainer = Color(0xFF063820),
    secondaryContainer = Color(0xFFE4EEE8), onSecondaryContainer = Color(0xFF18304A),
    background = Color(0xFFF6F8F7), onBackground = Color(0xFF18304A),
    surface = Color.White, onSurface = Color(0xFF18304A),
    surfaceVariant = Color(0xFFE7EFED), onSurfaceVariant = Color(0xFF566A73)
)

internal val previewUi: Boolean @Composable get() = booleanResource(R.bool.preview_ui)

private val PreviewDark = DarkColorScheme.copy(
    primary = Color(0xFF77E4BA), onPrimary = Color(0xFF043629),
    background = Color(0xFF0D1419), onBackground = Color(0xFFF3F7F8),
    surface = Color(0xFF19242C), onSurface = Color(0xFFF3F7F8),
    surfaceVariant = Color(0xFF25343D), onSurfaceVariant = Color(0xFFB3C3CB),
    surfaceContainerLow = Color(0xFF141E25), surfaceContainer = Color(0xFF19242C),
    surfaceContainerHigh = Color(0xFF213039), surfaceContainerHighest = Color(0xFF2B3B45),
    outline = Color(0xFF83959F), outlineVariant = Color(0xFF374750)
)

private val PreviewLight = LightColorScheme.copy(
    background = Color(0xFFF2F6F6), onBackground = Color(0xFF132630),
    onSurface = Color(0xFF132630), onSurfaceVariant = Color(0xFF4E626D),
    surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEBF2F2), surfaceContainerHighest = Color(0xFFDFEAEB),
    outline = Color(0xFF70828C), outlineVariant = Color(0xFFCDDADB)
)

private val PreviewShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp)
)

@Composable
fun JobTrackerTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val preview = previewUi
    MaterialTheme(
        colorScheme = when {
            preview && darkTheme -> PreviewDark
            preview -> PreviewLight
            darkTheme -> DarkColorScheme
            else -> LightColorScheme
        },
        shapes = if (preview) PreviewShapes else MaterialTheme.shapes,
        typography = Typography,
        content = content
    )
}
