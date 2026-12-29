package ai.muse.archproto

import kotlin.math.abs

/** 同じ件数を分割せず、直近の出現頻度がなるべく均等になるように色を割り当てる。 */
internal class HistoryScale(counts: Collection<Int>) {
    private val limits: List<Int>
    private val levels: List<Int>

    init {
        val sample = counts.take(100).sorted()
        // 各件数の最終位置だけを境界候補にする。最後の件数は常に最上位の色に残す。
        val ends = (1 until sample.size).filter { sample[it - 1] != sample[it] }
        levels = when (ends.size) {
            0 -> listOf(0)
            1 -> listOf(0, 3)
            2 -> listOf(0, 1, 3)
            else -> listOf(0, 1, 2, 3)
        }
        val groups = levels.size
        var next = 0
        limits = (1 until groups).map { group ->
            // 後続の色にも最低1種類ずつ確保し、目標の累積割合に最も近い位置を選ぶ。
            val last = ends.size - (groups - group)
            val cut = (next..last).minBy { abs(ends[it] * groups - sample.size * group) }
            next = cut + 1
            sample[ends[cut] - 1]
        }
    }

    fun level(count: Int): Int = levels[limits.count { count > it }]
}
