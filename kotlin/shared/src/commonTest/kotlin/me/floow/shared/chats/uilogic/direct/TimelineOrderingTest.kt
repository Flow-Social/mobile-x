package me.floow.shared.chats.uilogic.direct

import me.floow.shared.chats.model.ChatDeliveryState
import me.floow.shared.chats.model.ChatMessageItemModel
import kotlin.test.Test
import kotlin.test.assertEquals

class TimelineOrderingTest {
    private fun message(id:Long, time:Long, key:String? = null) =
        ChatMessageItemModel(id=id, clientMessageId=key, text="msg-$id", createdAtMillis=time,
            isOutgoing=true, deliveryState=if(id>0) ChatDeliveryState.SENT else ChatDeliveryState.SENDING)

    @Test fun serverIdsWinOverClockAndPendingCannotReplaceConfirmed() {
        val reducer = ChatTimelineReducer()
        val merged = reducer.mergeMessages(listOf(message(20,1),message(10,100),message(30,0,"same"), message(-1,500,"same"),message(-2,3)))
        assertEquals(listOf(10L,20L,30L,-2L), merged.map { it.id })
        assertEquals(ChatDeliveryState.SENT, merged[2].deliveryState)
    }
    @Test fun keyedAckCollapsesAnUnkeyedHistoryRowAndOptimisticTwin() {
        val reducer = ChatTimelineReducer()
        val key = "same"
        val merged = reducer.mergeMessages(listOf(message(20,1), message(-1,500,key), message(20,2,key)))
        assertEquals(listOf(20L), merged.map { it.id })
        assertEquals(key, merged.single().clientMessageId)
        assertEquals(ChatDeliveryState.SENT, merged.single().deliveryState)
    }
}
