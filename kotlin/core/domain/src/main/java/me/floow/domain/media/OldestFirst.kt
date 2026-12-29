package me.floow.domain.media

/** Heapify once; discard only as many oldest entries as required by the byte budget. */
class OldestFirst<T>(entries: List<T>, private val comparator: Comparator<T>) {
    private val heap = entries.toMutableList()
    init {
        for (index in (heap.size / 2 - 1) downTo 0) siftDown(index)
    }
    fun pop(): T? {
        if (heap.isEmpty()) return null
        val first = heap[0]
        val last = heap.removeAt(heap.lastIndex)
        if (heap.isNotEmpty()) { heap[0] = last; siftDown(0) }
        return first
    }
    private fun siftDown(start: Int) {
        var index = start
        while (true) {
            var child = index * 2 + 1
            if (child >= heap.size) return
            if (child + 1 < heap.size && comparator.compare(heap[child + 1], heap[child]) < 0) child++
            if (comparator.compare(heap[index], heap[child]) <= 0) return
            val value = heap[index]; heap[index] = heap[child]; heap[child] = value
            index = child
        }
    }
}
