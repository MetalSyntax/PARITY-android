package com.metalsyntax.paritykt.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreetTest {
    @Test fun gap() {
        assertEquals(15.0, Street.gapPct(100.0, 115.0)!!, 0.001)
        assertNull(Street.gapPct(0.0, 115.0))
        assertNull(Street.gapPct(100.0, 0.0))
        assertEquals(-10.0, Rates(bcvUsd = 100.0, p2pUsd = 90.0).gapPct!!, 0.001)
    }

    @Test fun billWithChargesAndSplit() {
        val b = Street.bill(100.0, Street.defaultCharges(), 4)
        // IVA 16 + servicio 10 + propina 10 = 136; IGTF apagado no suma
        assertEquals(136.0, b.total, 0.001)
        assertEquals(34.0, b.perPerson, 0.001)
        assertEquals(3, b.lines.size)
        val noTip = Street.bill(50.0, listOf(Street.BillCharge("kt_iva", 16.0, true), Street.BillCharge("kt_tip", 10.0, false)), 1)
        assertEquals(58.0, noTip.total, 0.001)
        assertEquals(58.0, noTip.perPerson, 0.001)
    }

    @Test fun mixedPaymentSplitsAtBothRates() {
        val m = Street.mixedPayment(100.0, 40.0, 900.0, 1100.0)
        assertEquals(36_000.0, m.bcvVes, 0.001)
        assertEquals(60.0, m.p2pUsd, 0.001)
        assertEquals(66_000.0, m.p2pVes, 0.001)
        // la parte BCV nunca supera el total
        val clamped = Street.mixedPayment(10.0, 99.0, 900.0, 1100.0)
        assertEquals(9_000.0, clamped.bcvVes, 0.001)
        assertEquals(0.0, clamped.p2pUsd, 0.001)
    }

    @Test fun convertBetweenCurrencies() {
        assertEquals(90_000.0, Street.convert(100.0, Currency.USD, Currency.VES, 900.0, 950.0), 0.001)
        assertEquals(100.0, Street.convert(90_000.0, Currency.VES, Currency.USD, 900.0, 950.0), 0.001)
        assertEquals(50.0, Street.convert(50.0, Currency.USD, Currency.USDT, 900.0, 950.0), 0.001)
        assertEquals(95_000.0, Street.convert(100.0, Currency.EUR, Currency.VES, 900.0, 950.0), 0.001)
    }
}
