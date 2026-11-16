package com.metalsyntax.paritykt.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class AmountEditTest {
    @Test fun typingAtEndWorksAsBefore() {
        assertEquals("270" to -1, editAmount("27", -1, "0"))
        assertEquals("27" to -1, editAmount("270", -1, "⌫"))
        assertEquals("0." to -1, editAmount("", -1, "."))
    }

    @Test fun editsAtCaretKeepTheRest() {
        // 270 → corregir el primer dígito sin borrar todo: cursor después del 2, borrar y escribir 3 → 370
        val (a1, c1) = editAmount("270", 1, "⌫")
        assertEquals("70" to 0, a1 to c1)
        assertEquals("370" to 1, editAmount(a1, c1, "3"))
        // insertar en medio
        assertEquals("2570" to 2, editAmount("270", 1, "5"))
    }

    @Test fun decimalPointOnlyOncePerNumber() {
        assertEquals("27.5" to 2, editAmount("27.5", 2, "."))   // ya hay punto en ese número
        assertEquals("2.75" to 2, editAmount("275", 1, "."))
    }
}
