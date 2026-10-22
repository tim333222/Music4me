@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.mymusic.playback

import androidx.media3.common.C
import androidx.media3.exoplayer.source.ShuffleOrder
import kotlin.random.Random

/**
 * Shuffle that respects your queue (like Spotify): songs added with "Als Nächstes" or "Zur Warteschlange" play
 * right after the current one even when shuffle is on. Only a fresh list is shuffled randomly.
 */
class QueueShuffleOrder(private val shuffled: IntArray, private val random: Random = Random.Default) : ShuffleOrder {
    private val position = IntArray(shuffled.size).also { p -> shuffled.forEachIndexed { i, v -> p[v] = i } }

    override fun getLength() = shuffled.size
    override fun getNextIndex(index: Int): Int = (position[index] + 1).let { if (it < shuffled.size) shuffled[it] else C.INDEX_UNSET }
    override fun getPreviousIndex(index: Int): Int = (position[index] - 1).let { if (it >= 0) shuffled[it] else C.INDEX_UNSET }
    override fun getLastIndex() = if (shuffled.isEmpty()) C.INDEX_UNSET else shuffled.last()
    override fun getFirstIndex() = if (shuffled.isEmpty()) C.INDEX_UNSET else shuffled.first()

    override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int): ShuffleOrder {
        val shifted = shuffled.map { if (it >= insertionIndex) it + insertionCount else it }
        val added = (insertionIndex until insertionIndex + insertionCount).toList()
        val result = if (shifted.isEmpty()) added.shuffled(random) // a new list: really shuffled
        else {
            // right after the song that comes before the insertion point (the current one, or the last queued one)
            val at = if (insertionIndex > 0) shifted.indexOf(insertionIndex - 1) + 1 else 0
            shifted.take(at) + added + shifted.drop(at)
        }
        return QueueShuffleOrder(result.toIntArray(), random)
    }

    override fun cloneAndRemove(indexFrom: Int, indexToExclusive: Int): ShuffleOrder {
        val n = indexToExclusive - indexFrom
        return QueueShuffleOrder(shuffled.filter { it < indexFrom || it >= indexToExclusive }.map { if (it >= indexToExclusive) it - n else it }.toIntArray(), random)
    }

    override fun cloneAndClear(): ShuffleOrder = QueueShuffleOrder(IntArray(0), random)
}
