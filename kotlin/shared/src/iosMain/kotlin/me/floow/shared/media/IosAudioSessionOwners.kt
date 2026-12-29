package me.floow.shared.media

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.setActive
import platform.AVFAudio.AVAudioSessionCategoryOptionDefaultToSpeaker
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.Foundation.NSRecursiveLock

/** The system audio session is process-wide. One recorder/player cannot deactivate another. */
@OptIn(ExperimentalForeignApi::class)
internal object IosAudioSessionOwners {
    enum class Mode { Playback, Recording }
    private val lock = NSRecursiveLock()
    private val owners = mutableMapOf<Any, Mode>()
    private var activeMode: Mode? = null

    fun acquire(owner: Any, mode: Mode): Boolean {
        lock.lock()
        try {
            val previous = owners.put(owner, mode)
            if (apply(reactivate = true)) return true
            if (previous == null) owners.remove(owner) else owners[owner] = previous
            apply(reconfigure = true)
            return false
        } finally { lock.unlock() }
    }

    fun release(owner: Any) {
        lock.lock()
        try {
            if (owners.remove(owner) != null) apply()
        } finally { lock.unlock() }
    }

    private fun apply(reactivate: Boolean = false, reconfigure: Boolean = false): Boolean {
        val desired = when {
            Mode.Recording in owners.values -> Mode.Recording
            owners.isNotEmpty() -> Mode.Playback
            else -> null
        }
        val session = AVAudioSession.sharedInstance()
        if (desired == activeMode && !reconfigure) {
            return if (desired != null && reactivate) session.setActive(true, error = null) else true
        }
        if (desired == null) {
            if (!session.setActive(false, withOptions = AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, error = null)) return false
        } else {
            val category = if (desired == Mode.Recording) {
                session.setCategory(AVAudioSessionCategoryPlayAndRecord,
                    withOptions = AVAudioSessionCategoryOptionDefaultToSpeaker, error = null)
            } else session.setCategory(AVAudioSessionCategoryPlayback, error = null)
            if (!category || !session.setActive(true, error = null)) return false
        }
        activeMode = desired
        return true
    }
}
