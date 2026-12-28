package com.evanchubbuck.jobtracker

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneFormattingTest {
    @Test fun formatsTenDigitNumbersAsTheyAreTyped() {
        assertEquals("219", displayPhone(phoneInput("219")))
        assertEquals("219-8", displayPhone(phoneInput("2198")))
        assertEquals("555-010", displayPhone(phoneInput("555010")))
        assertEquals("555-0100", displayPhone(phoneInput("5550100")))
        assertEquals("555-0100", displayPhone(phoneInput("555-0100")))
        assertEquals("219-555-01", displayPhone(phoneInput("21955501")))
        assertEquals("219-555-0142", displayPhone(phoneInput("2195550142")))
        assertEquals("219-555-0142", displayPhone(phoneInput("219-555-0142")))
    }

    @Test fun preservesInternationalNumbers() {
        assertEquals("+1 219 555 0142", displayPhone(phoneInput("+1 219 555 0142")))
        assertEquals("12195550142", displayPhone(phoneInput("12195550142")))
    }

    @Test fun theCursorStaysBesideTheSameDigitAtEveryLength() {
        for (length in 1..10) {
            val digits = "2195550142".take(length)
            val shown = PhoneVisualTransformation.filter(androidx.compose.ui.text.AnnotatedString(digits))
            for (offset in 0..length) {
                val moved = shown.offsetMapping.originalToTransformed(offset)
                assertEquals("$length digits, cursor $offset", digits.take(offset), shown.text.text.take(moved).filter(Char::isDigit))
                assertEquals(offset, shown.offsetMapping.transformedToOriginal(moved))
            }
            assertEquals(shown.text.length, shown.offsetMapping.originalToTransformed(length))
        }
    }
}
