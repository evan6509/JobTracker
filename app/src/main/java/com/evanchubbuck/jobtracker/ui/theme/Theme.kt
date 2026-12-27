package com.evanchubbuck.jobtracker.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp

private val RoundShapes = Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(22.dp), large = RoundedCornerShape(24.dp))

@Composable
fun JobTrackerTheme(
    darkTheme: Boolean = true,
    look: Look = if (darkTheme) Look.Dark else Look.Light,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalLook provides look) {
        MaterialTheme(colorScheme = look.scheme, shapes = RoundShapes, typography = Typography, content = content)
    }
}
