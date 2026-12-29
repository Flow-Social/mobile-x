package me.floow.shared.comments

private class InMemoryCommentsReadCursorStorage : CommentsReadCursorStorage {
    private val values = mutableMapOf<String, Long>()
    override fun keys(): List<String> = synchronized(values) { values.keys.toList() }
    override fun get(key: String): Long = synchronized(values) { values[key] ?: 0L }
    override fun set(key: String, value: Long) { synchronized(values) { values[key] = value } }
    override fun remove(key: String) { synchronized(values) { values.remove(key) } }
}

internal actual fun createCommentsReadCursorStorage(): CommentsReadCursorStorage =
    InMemoryCommentsReadCursorStorage()
