package com.usepocket.geologger.walk

/**
 * 歩数を1分ごとに残す仕組み（1.8〜）。
 *
 * 歩数センサーは1歩ごとに知らせてくるが、電池のため最大10秒分まとめて届く。届いた歩数を
 * その歩数の時刻の「分」ごとに足しておき、1分おきに DB（step_minutes）へ書き出す。
 * あわせて「センサーを聞いていた時間」（step_monitor）も残し、歩数 0 と「計測していない」を区別する。
 */
class StepAccumulator {
    private val pending = LinkedHashMap<Long, Int>()

    /** tMs の時刻に n 歩 */
    fun add(tMs: Long, n: Int) {
        if (n <= 0) return
        val minute = tMs / 60_000 * 60
        pending[minute] = (pending[minute] ?: 0) + n
    }

    /** たまっている分を取り出して空にする（分の先頭の秒 → 歩数） */
    fun drain(): Map<Long, Int> {
        val out = LinkedHashMap(pending)
        pending.clear()
        return out
    }

    val isEmpty: Boolean get() = pending.isEmpty()
}

/** 棒グラフの1本。coverage はその区間のうち計測していた割合（0〜1） */
data class StepBin(val startSec: Long, val endSec: Long, val steps: Int, val coverage: Double)

object StepBins {
    /**
     * 期間を binSec ごとに区切って歩数を足し、計測していた割合を出す。
     * @param minutes 分の先頭の秒 → 歩数
     * @param spans 計測していた区間（開始秒, 終了秒）
     */
    fun build(
        minutes: Map<Long, Int>,
        spans: List<Pair<Long, Long>>,
        fromSec: Long,
        toSec: Long,
        binSec: Long = 300,
    ): List<StepBin> {
        if (toSec <= fromSec || binSec <= 0) return emptyList()
        val start = fromSec / binSec * binSec
        val out = ArrayList<StepBin>()
        var b0 = start
        while (b0 < toSec) {
            val b1 = b0 + binSec
            val steps = minutes.entries.sumOf { (m, n) -> if (m >= b0 && m < b1) n else 0 }
            val lo = maxOf(b0, fromSec)
            val hi = minOf(b1, toSec)
            val len = (hi - lo).coerceAtLeast(1)
            val covered = spans.sumOf { (s, e) -> (minOf(e, hi) - maxOf(s, lo)).coerceAtLeast(0) }
            // 計測区間が重なっていても 1 を超えないように。歩数があれば少なくとも計測はしていた
            val cov = (covered.toDouble() / len).coerceIn(0.0, 1.0).let { if (steps > 0) maxOf(it, 0.5) else it }
            out += StepBin(b0, b1, steps, cov)
            b0 = b1
        }
        return out
    }
}
