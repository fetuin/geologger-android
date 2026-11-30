package com.usepocket.geologger.walk

import kotlin.math.ceil
import kotlin.math.max

/** 歩行中に一定間隔で残す途中経過。距離と歩数はそこまでの累計。時刻は秒 */
data class WalkSample(val t: Long, val distM: Double, val steps: Int)

/**
 * グラフの1点。x は歩き始めからの分（横軸が時間）か km（横軸が距離）。
 * value が null の点は線を切る（データなし）
 */
data class SeriesPoint(val x: Double, val value: Double?)

/** 横軸 */
enum class XAxis { TIME, DISTANCE }

/** 縦軸 */
enum class Metric { SPEED, STRIDE, CADENCE }

data class WalkSeriesResult(
    /** 速度（km/h） */
    val speed: List<SeriesPoint>,
    /** 歩幅（m） */
    val stride: List<SeriesPoint>,
    /** 1点あたりの区間の長さ（秒） */
    val bucketSec: Long,
    /** ピッチ（歩/分） */
    val cadence: List<SeriesPoint> = emptyList(),
) {
    fun of(m: Metric) = when (m) {
        Metric.SPEED -> speed
        Metric.STRIDE -> stride
        Metric.CADENCE -> cadence
    }
}

/**
 * 途中経過のサンプルから、速度と歩幅の推移を作る。
 *
 * 10秒ごとのサンプルをそのまま差分にすると、距離が10m刻みで増える（WalkDistance の基準点方式）
 * せいでギザギザになる。そこで1分以上の区間に区切り、区間の境目の累計値をサンプルから
 * 直線で補って差分を取る。止まっていた区間は速度 0 になり、歩数が足りない区間の歩幅は出さない。
 */
object WalkSeries {

    /** 区間の長さ。1分以上で、点が50個くらいに収まるよう30秒単位で伸ばす */
    fun bucketSec(durationSec: Long): Long {
        val raw = ceil(durationSec / 50.0 / 30.0).toLong() * 30
        return max(60L, raw)
    }

    /** 横軸が距離のときの区間の長さ（m）。100m 以上で、点が50個くらいに収まるよう50m単位で伸ばす */
    fun bucketM(distM: Double): Double = max(100.0, ceil(distM / 50.0 / 50.0) * 50)

    /** 歩き始め（0m・0歩）を必ず先頭に置き、時刻順にそろえたサンプル */
    private fun normalized(samples: List<WalkSample>, startT: Long, endT: Long): List<WalkSample> {
        val pts = ArrayList<WalkSample>(samples.size + 2)
        pts += WalkSample(startT, 0.0, 0)
        samples.filter { it.t in (startT + 1)..endT }.sortedBy { it.t }.forEach { pts += it }
        val last = pts.last()
        if (last.t < endT) pts += WalkSample(endT, last.distM, last.steps)
        return pts
    }

    /**
     * 1回の歩行の推移。横軸・区間の長さを指定できる（何回分かを重ねるときは区間をそろえる）。
     * @param bucket 横軸が時間なら秒、距離なら m。null なら、その歩行に合わせて決める
     */
    fun profile(
        samples: List<WalkSample>,
        startT: Long,
        endT: Long,
        axis: XAxis,
        metric: Metric,
        bucket: Double? = null,
    ): List<SeriesPoint> = when (axis) {
        XAxis.TIME -> build(samples, startT, endT, bucket?.toLong()).of(metric)
        XAxis.DISTANCE -> byDistance(samples, startT, endT, metric, bucket)
    }

    /** 横軸を「歩き始めからの距離」にした推移。区間の境目の時刻・歩数を距離から直線で補う */
    private fun byDistance(
        samples: List<WalkSample>, startT: Long, endT: Long, metric: Metric, bucket: Double?,
    ): List<SeriesPoint> {
        if (endT <= startT || samples.isEmpty()) return emptyList()
        val pts = normalized(samples, startT, endT)
        val total = pts.last().distM
        if (total <= 0) return emptyList()
        val b = bucket ?: bucketM(total)

        fun at(d: Double): Pair<Double, Double> {           // (時刻, 歩数)
            for (i in 1 until pts.size) {
                val q = pts[i]
                if (d <= q.distM) {
                    val p = pts[i - 1]
                    val f = if (q.distM == p.distM) 1.0 else (d - p.distM) / (q.distM - p.distM)
                    return (p.t + (q.t - p.t) * f) to (p.steps + (q.steps - p.steps) * f)
                }
            }
            return pts.last().t.toDouble() to pts.last().steps.toDouble()
        }

        val out = ArrayList<SeriesPoint>()
        var d0 = 0.0
        while (d0 < total) {
            val d1 = minOf(d0 + b, total)
            val span = d1 - d0
            // 最後の端数が区間の半分に満たなければ捨てる
            if (span >= b / 2 || d0 == 0.0) {
                val (t0, s0) = at(d0)
                val (t1, s1) = at(d1)
                val dt = t1 - t0
                val ds = s1 - s0
                val v = when (metric) {
                    Metric.SPEED -> if (dt > 0) span / dt * 3.6 else null
                    Metric.STRIDE -> if (ds >= WalkRules.STRIDE_MIN_STEPS) (span / ds).takeIf { it <= WalkRules.STRIDE_MAX_M } else null
                    Metric.CADENCE -> if (dt >= 20) ds / dt * 60 else null
                }
                out += SeriesPoint((d0 + d1) / 2 / 1000.0, v)
            }
            d0 = d1
        }
        return out
    }

    fun build(samples: List<WalkSample>, startT: Long, endT: Long, bucketOverride: Long? = null): WalkSeriesResult {
        val dur = endT - startT
        val bucket = bucketOverride ?: bucketSec(dur)
        if (dur <= 0 || samples.isEmpty()) return WalkSeriesResult(emptyList(), emptyList(), bucket)

        val pts = normalized(samples, startT, endT)

        val speed = ArrayList<SeriesPoint>()
        val stride = ArrayList<SeriesPoint>()
        val cadence = ArrayList<SeriesPoint>()
        var b0 = startT
        while (b0 < endT) {
            val b1 = minOf(b0 + bucket, endT)
            val span = b1 - b0
            // 最後の端数があまりに短いと速度が暴れるので捨てる
            if (span >= 20 || b0 == startT) {
                val (d0, s0) = at(pts, b0)
                val (d1, s1) = at(pts, b1)
                val dd = (d1 - d0).coerceAtLeast(0.0)
                val ds = s1 - s0
                val mid = ((b0 + b1) / 2.0 - startT) / 60.0
                speed += SeriesPoint(mid, if (span > 0) dd / span * 3.6 else null)
                val st = if (ds >= WalkRules.STRIDE_MIN_STEPS && dd > 0) dd / ds else null
                stride += SeriesPoint(mid, st?.takeIf { it <= WalkRules.STRIDE_MAX_M })
                cadence += SeriesPoint(mid, if (span >= 20) ds / span * 60 else null)
            }
            b0 = b1
        }
        return WalkSeriesResult(speed, stride, bucket, cadence)
    }

    /** 時刻 t の累計距離・累計歩数を、前後のサンプルから直線で補う */
    private fun at(pts: List<WalkSample>, t: Long): Pair<Double, Double> {
        if (t <= pts.first().t) return pts.first().distM to pts.first().steps.toDouble()
        for (i in 1 until pts.size) {
            val b = pts[i]
            if (t <= b.t) {
                val a = pts[i - 1]
                val f = if (b.t == a.t) 1.0 else (t - a.t).toDouble() / (b.t - a.t)
                return (a.distM + (b.distM - a.distM) * f) to (a.steps + (b.steps - a.steps) * f)
            }
        }
        return pts.last().distM to pts.last().steps.toDouble()
    }

    /** 平均歩幅（m）。GPS が取れていない・歩数が少ないときは出さない */
    fun avgStride(distM: Double, fixes: Int, steps: Int): Double? =
        if (fixes < 3 || steps < WalkRules.STRIDE_MIN_STEPS || distM <= 0) null
        else (distM / steps).takeIf { it <= WalkRules.STRIDE_MAX_M }

    /** 1分あたりの歩数 */
    fun cadence(steps: Int, durationMs: Long): Double? =
        if (durationMs < 60_000 || steps <= 0) null else steps / (durationMs / 60_000.0)
}
