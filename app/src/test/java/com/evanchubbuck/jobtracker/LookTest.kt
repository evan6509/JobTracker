package com.evanchubbuck.jobtracker

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
    private fun contrast(a: Color, b: Color): Float {
        val (low, high) = listOf(a.luminance(), b.luminance()).sorted()
        return (high + 0.05f) / (low + 0.05f)
    }

    /** Text sits on the backdrop, on cards and on buttons, wherever the backdrop's tints fall. */
    @Test
    fun textIsReadableInEveryTheme() {
        val problems = mutableListOf<String>()
        for (choice in Appearance.entries) for (phoneIsDark in listOf(true, false)) {
            val look = choice.look(phoneIsDark)
            fun check(what: String, text: Color, on: Color) {
                val value = contrast(text, on)
                if (value < 4.5f) problems += "${choice.label} $what: %.2f".format(value)
            }
            for (back in look.tints + look.base) {
                val card = look.glass.compositeOver(back)
                val spots = mapOf("backdrop" to back, "card" to card, "button" to look.button.compositeOver(back), "card button" to look.button.compositeOver(card))
                for ((spot, color) in spots) {
                    check("accent on $spot", look.accent, color)
                    if (spot == "backdrop" || spot == "card") {
                        check("text on $spot", look.ink, color); check("muted on $spot", look.muted, color); check("error on $spot", look.error, color)
                    }
                }
                val tag = if (look.dark) Color(0xFFE3BC66) else Color(0xFF6B4900)
                check("planning tag", tag, tag.copy(alpha = 0.14f).compositeOver(card))
                check("active tag", look.accent, look.accent.copy(alpha = 0.14f).compositeOver(card))
                check("tab", look.accent, look.accent.copy(alpha = 0.04f).compositeOver(back))
            }
            check("main button", Color.White, look.fill)
            check("menu text", look.ink, look.sheet); check("menu muted", look.muted, look.sheet); check("menu accent", look.accent, look.sheet)
            check("tonal button", look.scheme.onSecondaryContainer, look.scheme.secondaryContainer)
        }
        assertTrue(problems.distinct().joinToString("\n"), problems.isEmpty())
    }
}
