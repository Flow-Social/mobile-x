package me.floow.shared.profile.ui.segments.content

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.floow.shared.profile.ui.model.ProfilePostItem
import me.floow.shared.profile.uilogic.ProfilePostSyncState

class ProfilePostMenuActionsTest {
    private val post = ProfilePostItem(
        id = "fixture",
        description = "Synthetic post",
        viewerUrls = emptyList(),
        previewUrls = emptyList(),
        likesCount = 0,
        commentsCount = 0,
    )

    @Test fun ownerActionsPreserveSeparateShareEditAndDeleteSections() {
        val actions = profilePostMenuActions(post, isSelf = true)

        assertEquals(listOf(ProfilePostMenuAction.Share, ProfilePostMenuAction.Edit, ProfilePostMenuAction.Delete), actions)
        assertEquals(listOf(false, true, true), actions.map { it.sectionBreakBefore })
    }

    @Test fun visitorsOnlyGetTheExistingShareAction() {
        assertEquals(listOf(ProfilePostMenuAction.Share), profilePostMenuActions(post, isSelf = false))
    }

    @Test fun failedLocalUploadsOfferRetryAndDeleteOnlyToTheOwner() {
        val failed = post.copy(isOptimistic = true, syncState = ProfilePostSyncState.FAILED)
        val failedByLegacyFlag = failed.copy(syncState = null, optimisticState = "FAILED")
        val expected = listOf(ProfilePostMenuAction.Retry, ProfilePostMenuAction.Delete)

        assertEquals(expected, profilePostMenuActions(failed, isSelf = true))
        assertEquals(expected, profilePostMenuActions(failedByLegacyFlag, isSelf = true))
        assertTrue(profilePostMenuActions(failed, isSelf = false).isEmpty())
    }

    @Test fun unrelatedSourceDisposalCannotDismissTheActiveHostedMenu() {
        val host = ProfilePostMenuHostState<Any>()
        val firstOwner = Any()
        val nextOwner = Any()
        val firstMenu = Any()
        val nextMenu = Any()

        host.update(firstOwner, firstMenu)
        host.update(nextOwner, null)
        assertSame(firstMenu, host.presentation)

        host.update(nextOwner, nextMenu)
        host.update(firstOwner, null)
        assertSame(nextMenu, host.presentation)

        host.update(nextOwner, null)
        assertNull(host.presentation)
    }

    @Test fun sendingOrOptimisticPostsDoNotExposeLongPressActions() {
        val pending = post.copy(isOptimistic = true, optimisticState = "PENDING")
        assertTrue(profilePostMenuActions(pending, isSelf = true).isEmpty())
        assertTrue(profilePostMenuActions(pending, isSelf = false).isEmpty())
    }
}
