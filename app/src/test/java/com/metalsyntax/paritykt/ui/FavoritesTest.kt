package com.metalsyntax.paritykt.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FavoritesTest {
    @Test fun fillsToThreeWithoutDuplicatesOrHome() {
        assertEquals(listOf(Route.GOALS, Route.WALLETS, Route.ANALYSIS), fillFavorites(listOf(Route.GOALS, Route.HOME, Route.GOALS)))
        assertEquals(FAV_DEFAULT.take(3), fillFavorites(emptyList()))
        assertEquals(listOf(Route.TX, Route.PLAN, Route.SHOPPING), fillFavorites(listOf(Route.TX, Route.PLAN, Route.SHOPPING, Route.GOALS)))
    }

    @Test fun replacingSwapsInsteadOfRemoving() {
        val bar = listOf(Route.WALLETS, Route.ANALYSIS, Route.PROFILE)
        // nueva ruta: ocupa la casilla
        assertEquals(listOf(Route.GOALS, Route.ANALYSIS, Route.PROFILE), swapQuick(bar, Route.WALLETS, Route.GOALS))
        // ruta que ya estaba en la barra: intercambian lugar, nunca se pierde una casilla
        assertEquals(listOf(Route.PROFILE, Route.ANALYSIS, Route.WALLETS), swapQuick(bar, Route.WALLETS, Route.PROFILE))
    }
}
