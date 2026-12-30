package com.doorking.gate.navigation

import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AppNavigationBackStackTest {

    @Test
    fun matchingRootRetainsNestedRoutes() {
        val stack = mutableListOf<NavKey>(AppRoute.GatePicker, AppRoute.AccountSettings)
        syncBackStackRoot(stack, AppRoute.GatePicker)
        assertEquals(listOf<NavKey>(AppRoute.GatePicker, AppRoute.AccountSettings), stack)
    }

    @Test
    fun differentRootReplacesEntireStack() {
        val stack = mutableListOf<NavKey>(AppRoute.GatePicker, AppRoute.AccountSettings)
        syncBackStackRoot(stack, AppRoute.SignIn)
        assertEquals(listOf<NavKey>(AppRoute.SignIn), stack)
    }

    @Test
    fun restoredStaffRootIsNeverVisibleWhenSignedOut() {
        val restored = listOf<NavKey>(AppRoute.StaffGate("2145550100"), AppRoute.AccountSettings)
        assertEquals(listOf<NavKey>(AppRoute.SignIn), visibleBackStack(restored, AppRoute.SignIn))
    }

    @Test
    fun matchingRootShowsNestedRoutes() {
        val stack = listOf<NavKey>(AppRoute.GatePicker, AppRoute.AccountSettings)
        assertSame(stack, visibleBackStack(stack, AppRoute.GatePicker))
    }
}
