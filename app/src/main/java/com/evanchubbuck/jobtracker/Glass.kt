package com.evanchubbuck.jobtracker

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.evanchubbuck.jobtracker.ui.theme.LocalLook

internal val GlassShape = RoundedCornerShape(22.dp)

/** A see-through card with a light edge. */
@Composable
internal fun GlassCard(modifier: Modifier = Modifier, edge: Color = LocalLook.current.glassEdge, content: @Composable ColumnScope.() -> Unit) =
    Card(modifier, shape = GlassShape, border = BorderStroke(1.dp, edge),
        colors = CardDefaults.cardColors(containerColor = LocalLook.current.glass, contentColor = UiInk), content = content)

/** The app's second-choice button. */
@Composable
internal fun GlassButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit) {
    val look = LocalLook.current
    OutlinedButton(onClick, modifier, enabled, border = BorderStroke(1.dp, look.glassEdge), contentPadding = contentPadding,
        colors = ButtonDefaults.outlinedButtonColors(containerColor = look.button, contentColor = green,
            disabledContainerColor = look.button.copy(alpha = look.button.alpha * 0.5f)), content = content)
}

/** The main action on a screen. */
@Composable
internal fun MainButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit) =
    Button(onClick, modifier, enabled, contentPadding = contentPadding,
        colors = ButtonDefaults.buttonColors(containerColor = LocalLook.current.fill, contentColor = Color.White), content = content)

@Composable
internal fun AppearancePicker(selected: Appearance, onSelect: (Appearance) -> Unit, phoneIsDark: Boolean) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Appearance.entries.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { choice ->
                    val look = choice.look(phoneIsDark)
                    val on = choice == selected
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).selectable(on, role = Role.RadioButton) { onSelect(choice) }.padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(44.dp).border(if (on) 3.dp else 1.dp, if (on) green else muted.copy(alpha = 0.5f), CircleShape).padding(5.dp).clip(CircleShape)
                            .background(Brush.linearGradient(listOf(look.tints[0], look.base, look.tints[1]))), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(14.dp).background(look.accent, CircleShape))
                        }
                        Text(choice.label, color = if (on) green else UiInk, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
    }
}
