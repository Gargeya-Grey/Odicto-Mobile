package app.odicto.mobile.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldSymbolsTest {
    @Test fun everyLetterHasOneSymbolAndNoSymbolIsUsedTwice() {
        val symbols = ('a'..'z').map { HoldSymbols.symbolFor(it.toString()) }
        assertTrue(symbols.all { it != null && it.length == 1 })
        assertEquals(26, symbols.distinct().size)
        assertEquals(HoldSymbols.symbolFor("g"), HoldSymbols.symbolFor("G"))
        for (other in listOf("", "1", ",", "ab", "é")) assertNull(other, HoldSymbols.symbolFor(other))
    }

    @Test fun theMapFollowsTheRowsOfTheNumberPage() {
        assertEquals("%", HoldSymbols.symbolFor("q"))
        assertEquals("}", HoldSymbols.symbolFor("p"))
        assertEquals("@", HoldSymbols.symbolFor("a"))
        assertEquals(")", HoldSymbols.symbolFor("l"))
        assertEquals("*", HoldSymbols.symbolFor("z"))
        assertEquals("?", HoldSymbols.symbolFor("m"))
    }

    @Test fun aSmallLetterOffersItsSymbolThenItsCapitalAndACapitalOnlyItsSymbol() {
        assertEquals(listOf("&", "G"), HoldSymbols.choices("g"))
        assertEquals(listOf("&"), HoldSymbols.choices("G"))
        assertTrue(HoldSymbols.choices(",").isEmpty())
        assertTrue(HoldSymbols.choices("").isEmpty())
    }

    @Test fun theFirstChoiceAlwaysLandsInTheCellUnderTheFinger() {
        assertEquals(listOf("&", "G"), HoldSymbols.arrange(listOf("&", "G"), 0))
        assertEquals(listOf("G", "&"), HoldSymbols.arrange(listOf("&", "G"), 1))
        assertEquals(listOf("&"), HoldSymbols.arrange(listOf("&"), 3))
        assertEquals(listOf("b", "a", "c"), HoldSymbols.arrange(listOf("a", "b", "c"), 1))
    }
}
