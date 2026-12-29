package me.floow.shared.comments

import platform.Foundation.NSNumber
import platform.Foundation.NSUserDefaults

private class UserDefaultsCommentsReadCursorStorage : CommentsReadCursorStorage {
    private val defaults = NSUserDefaults.standardUserDefaults
    override fun keys(): List<String> = defaults.dictionaryRepresentation().keys.filterIsInstance<String>()
    override fun get(key: String): Long = (defaults.objectForKey(key) as? NSNumber)?.longLongValue ?: 0L
    override fun set(key: String, value: Long) { defaults.setObject(value, forKey = key) }
    override fun remove(key: String) { defaults.removeObjectForKey(key) }
}

internal actual fun createCommentsReadCursorStorage(): CommentsReadCursorStorage =
    UserDefaultsCommentsReadCursorStorage()
