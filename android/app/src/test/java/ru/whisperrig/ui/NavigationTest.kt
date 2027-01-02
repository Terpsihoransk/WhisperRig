package ru.whisperrig.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.whisperrig.R

class NavigationTest {
    @Test
    fun `bottom bar has five items in required order`() {
        assertEquals(
            listOf(
                Routes.DASHBOARD to R.string.nav_dashboard,
                Routes.YOUTRACK to R.string.nav_youtrack,
                Routes.OPENCODE to R.string.nav_opencode,
                Routes.SERVER to R.string.nav_server,
                Routes.MORE to R.string.nav_more,
            ),
            bottomItems.map { it.route to it.labelRes },
        )
        assertFalse(bottomItems.any { it.route == Routes.DISPATCHER })
    }

    @Test
    fun `bottom bar highlights its own tab and puts other sections under more`() {
        assertEquals(Routes.DASHBOARD, bottomBarActiveRoute(Routes.DASHBOARD))
        assertEquals(Routes.YOUTRACK, bottomBarActiveRoute(Routes.YOUTRACK))
        assertEquals(Routes.OPENCODE, bottomBarActiveRoute(Routes.OPENCODE))
        assertEquals(Routes.SERVER, bottomBarActiveRoute(Routes.SERVER))
        assertEquals(Routes.MORE, bottomBarActiveRoute(Routes.MORE))
        assertEquals(Routes.MORE, bottomBarActiveRoute(Routes.DISPATCHER))
        assertEquals(Routes.MORE, bottomBarActiveRoute(Routes.AGENTS))
        assertEquals(Routes.MORE, bottomBarActiveRoute(Routes.LEADS))
        assertEquals(Routes.MORE, bottomBarActiveRoute(Routes.LEAD_DETAIL))
        assertEquals(Routes.MORE, bottomBarActiveRoute(Routes.JARVIS))
    }

    @Test
    fun `rail keeps all sections available on wide screens in required order`() {
        assertEquals(
            listOf(
                Routes.DASHBOARD to R.string.nav_dashboard,
                Routes.YOUTRACK to R.string.nav_youtrack,
                Routes.OPENCODE to R.string.nav_opencode,
                Routes.SERVER to R.string.nav_server,
                Routes.DOCKER to R.string.nav_docker,
                Routes.DISPATCHER to R.string.nav_dispatcher,
                Routes.AGENTS to R.string.nav_agents,
                Routes.LEADS to R.string.nav_leads,
                Routes.JARVIS to R.string.nav_jarvis,
                Routes.NOTIFICATIONS to R.string.nav_notifications,
                Routes.SETTINGS to R.string.nav_settings,
            ),
            railItems.map { it.route to it.labelRes },
        )
    }

    @Test
    fun `rail keeps sections in bottom bar order first`() {
        assertEquals(
            listOf(
                Routes.DASHBOARD, Routes.YOUTRACK, Routes.OPENCODE, Routes.SERVER, Routes.MORE,
            ).filter { it != Routes.MORE },
            railItems.take(4).map { it.route },
        )
        assertEquals(
            listOf(
                Routes.DOCKER, Routes.DISPATCHER, Routes.AGENTS, Routes.LEADS, Routes.JARVIS,
                Routes.NOTIFICATIONS, Routes.SETTINGS,
            ),
            railItems.drop(4).map { it.route },
        )
    }

    @Test
    fun `leads rail item is hidden without access flag`() {
        assertTrue(visibleRailItems(showLeads = true).any { it.route == Routes.LEADS })
        assertFalse(visibleRailItems(showLeads = false).any { it.route == Routes.LEADS })
        assertEquals(railItems.size - 1, visibleRailItems(showLeads = false).size)
    }

    @Test
    fun `lead detail route encodes id and lives in shell routes`() {
        assertEquals("lead/abc-123", leadDetailRoute("abc-123"))
        assertTrue(Routes.shellRoutes.contains(Routes.LEADS))
        assertTrue(Routes.shellRoutes.contains(Routes.LEAD_DETAIL))
        assertTrue(Routes.shellRoutes.containsAll(railItems.map { it.route }))
    }

    @Test
    fun `main tabs match bottom bar sections and are shell routes`() {
        assertEquals(bottomItems.map { it.route }.toSet(), Routes.mainTabs)
        assertTrue(Routes.shellRoutes.containsAll(Routes.mainTabs))
        assertTrue(Routes.shellRoutes.containsAll(railItems.map { it.route }))
    }
}
