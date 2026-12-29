package ai.muse.archproto

/** 新しい順に最大100標本。境界と同数のものは常に同じ側に含める。 */
internal class HistoryScale(counts: Collection<Int>) {
    private val limits = counts.take(100).sorted().let { sample ->
        if (sample.size < 12) listOf(2, 4, 6)
        else (1..3).map { sample[(sample.size * it - 1) / 4] }
    }

    fun level(count: Int) = limits.count { count > it }
}

internal data class HistoryScales(val runs: HistoryScale, val days: HistoryScale)

/** 検索や削除のたびに色の基準が動かないよう、日付が変わるまで保持する。 */
internal class DailyHistoryScales {
    private var date = ""
    private val cache = mutableMapOf<Boolean, HistoryScales>()

    fun get(today: String, archive: Boolean, runs: Collection<Int>, days: Collection<Int>): HistoryScales {
        if (today != date) {
            date = today
            cache.clear()
        }
        return cache.getOrPut(archive) { HistoryScales(HistoryScale(runs), HistoryScale(days)) }
    }
}
