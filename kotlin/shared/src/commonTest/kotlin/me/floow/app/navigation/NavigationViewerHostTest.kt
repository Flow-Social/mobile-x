package me.floow.app.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NavigationViewerHostTest {
    @Test
    fun staleSurfaceCannotOpenOrDismissAnUnrelatedForegroundViewer() {
        val dismissed = mutableListOf<String>()
        val host = NavigationViewerHost<String> { dismissed += it }
        host.publish("post", "post", "post photo")
        assertEquals("post photo", host.activeFor("post"))
        assertNull(host.activeFor("sheet"))
        host.publish("sheet", "sheet", "sheet photo")
        host.publish("post", "sheet", null)
        host.publish("post", "sheet", "late photo")
        assertEquals("sheet photo", host.activeFor("sheet"))
        host.dismissUnless("next")
        assertNull(host.activeFor("sheet"))
        assertEquals(listOf("post photo", "late photo", "sheet photo"), dismissed)
    }
}
