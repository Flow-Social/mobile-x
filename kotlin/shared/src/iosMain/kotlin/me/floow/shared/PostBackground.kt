package me.floow.shared

import me.floow.shared.media.outbox.PostOutbox
import org.koin.mp.KoinPlatformTools

private fun postQueue() = KoinPlatformTools.defaultContext().get().get<PostOutbox>()

fun configurePostDelivery(schedule: () -> Unit) {
    postQueue().scheduleBackground = schedule
}

@Throws(Exception::class)
suspend fun awaitPostDelivery(): Boolean = postQueue().awaitPending()
