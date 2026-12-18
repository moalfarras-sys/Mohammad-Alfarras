package com.mo.moplayer

import com.mo.moplayer.data.repository.TitleRecovery
import org.junit.Assert.*
import org.junit.Test

class TitleRecoveryTest {
    @Test fun keepsAllTermsAndNumbers() {
        assertTrue(TitleRecovery.matches("singal late", "The Late Signal"))
        assertTrue(TitleRecovery.matches("sigal", "Signal"))
        assertTrue(TitleRecovery.matches("مدينه ٢", "مَدِينَة 2"))
        assertTrue(TitleRecovery.matches("افاق", "آفاق"))
        assertFalse(TitleRecovery.matches("Signal 2019", "Signal 2020"))
        assertFalse(TitleRecovery.matches("Singal Lake", "Signal Late"))
        assertFalse(TitleRecovery.matches("Star Wars", "Star Trek"))
    }

    @Test fun limitsAndEscapesPrefixExpression() {
        assertEquals("", TitleRecovery.prefixQuery("1234"))
        assertEquals("", TitleRecovery.prefixQuery("a".repeat(121)))
        assertFalse(TitleRecovery.prefixQuery("film*) OR title:").contains(':'))
        assertTrue(TitleRecovery.prefixQuery("افاق").contains("آف*"))
    }
}
