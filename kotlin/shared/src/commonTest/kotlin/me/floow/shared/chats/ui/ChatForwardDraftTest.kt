package me.floow.shared.chats.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.floow.domain.models.ChatForwardResult
import me.floow.domain.models.ChatForwardUnit
import me.floow.shared.chats.model.ChatMessageContent
import me.floow.shared.chats.model.ChatMessageItemModel

class ChatForwardDraftTest {
	@Test
	fun wholeAlbumUsesOneVisibleAnchorAndMixedUnitsKeepTheirOrder() {
		val draft = prepareChatForward(
			listOf(photo(77, "b", 1), photo(20, "a", 2), photo(72, "b", 0), text(40)),
			setOf("a", "b"),
		)!!
		assertEquals(
			listOf(ChatForwardUnit(listOf(20L), true), ChatForwardUnit(listOf(40L)), ChatForwardUnit(listOf(72L), true)),
			draft.units,
		)
		assertTrue(draft.hasAlbum)
	}

	@Test
	fun explicitlySelectedPhotoStaysSingleAndExplicitSubsetUsesSourcePositions() {
		val chosen = photo(50, "album", 4)
		assertFalse(prepareChatForward(listOf(chosen))!!.hasAlbum)
		assertEquals(
			listOf(ChatForwardUnit(listOf(59L, 50L))),
			prepareChatForward(listOf(chosen, photo(59, "album", 1), chosen))!!.units,
		)
	}

	@Test
	fun oldServerDoesNotGetAnyIndividualSendsForAnAlbumSelection() = runTest {
		val draft = prepareChatForward(listOf(text(3), photo(8, "album", 0)), setOf("album"))!!
		var singleCalls = 0
		var batchCalls = 0
		val result = dispatchChatForward(
			conversationId = 10,
			draft = draft,
			forwardBatch = { chat, units, key ->
				assertEquals(10L, chat)
				assertEquals(draft.requestKey, key)
				assertEquals(draft.units, units)
				batchCalls++
				ChatForwardResult.Unsupported
			},
			forwardSingle = { _, _, _, _ -> singleCalls++; true },
		)
		assertEquals(ChatForwardResult.Unsupported, result)
		assertEquals(1, batchCalls)
		assertEquals(0, singleCalls)
	}

	@Test
	fun requestsForOrdinaryMessagesHaveStableRetryKeys() = runTest {
		val draft = prepareChatForward(listOf(text(3), photo(8, "album", 0)))!!
		fun badBatch(): Nothing = error("ordinary messages should use the established API")
		val failed = dispatchChatForward(10, draft, { _, _, _ -> badBatch() }, { _, id, _, _ -> id == 3L })
		assertEquals(ChatForwardResult.Failed, failed)
		val retried = mutableListOf<Pair<Long, String>>()
		val sent = dispatchChatForward(10, draft, { _, _, _ -> badBatch() }, { _, id, _, key -> retried.add(id to key) })
		assertEquals(ChatForwardResult.Sent, sent)
		assertEquals(listOf(3L to (draft.requestKey + ":0"), 8L to (draft.requestKey + ":1")), retried)
	}

    @Test
    fun reopenedForwardRetriesTheSameOperationWithoutPersistingPreview() = runTest {
        val original = prepareChatForward(listOf(text(3), photo(8, "album", 0)))!!
        val encoded = DurableForwardRequest.from(original).encode()
        assertFalse(encoded.contains(original.preview.orEmpty()))
        val restored = DurableForwardRequest.decode(encoded)!!.toDraft()
        assertEquals(original.units, restored.units)
        assertEquals(original.requestKey, restored.requestKey)
        val attempts = mutableListOf<String>()
        val sent = dispatchChatForward(10, restored, { _, _, _ -> error("unused") },
            { _, _, _, key -> attempts.add(key) })
        assertEquals(ChatForwardResult.Sent, sent)
        assertEquals(listOf(original.requestKey + ":0", original.requestKey + ":1"), attempts)
    }

	private fun text(id: Long) = ChatMessageItemModel(
		id = id, senderDisplayName = "Саша", text = "Подпись", createdAtMillis = id, isOutgoing = false,
	)

	private fun photo(id: Long, album: String, position: Int) = text(id).copy(
		text = "",
		content = ChatMessageContent.Image(groupId = album, position = position, remoteUrl = "https://example.test/$id.jpg"),
	)
}
