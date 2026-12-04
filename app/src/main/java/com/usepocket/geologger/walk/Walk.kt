package com.usepocket.geologger.walk

import com.usepocket.geologger.geo.Geo
import java.util.Locale

/**
 * 歩行アクティビティーの判定に使う数値。実機で調整するときはここだけ触ればよい。
 *
 * 判定の流れ:
 *   止まっている ─(20秒以内に20歩)→ 歩行中 ─(60秒歩かない)→ 一時停止
 *   一時停止 ─(また20秒以内に20歩)→ 歩行中（同じアクティビティーの続き）
 *   一時停止 ─(最後の1歩から3分)→ 終了
 * 信号待ちくらいの立ち止まりでは1回の歩行が分かれない。
 *
 * 画面の「Start walk」で手動で始めた歩行（1.3〜）は、自動では一時停止も終了もせず、
 * 「End walk」を押すまで続く。そのあいだは測位も速いまま。
 */
object WalkRules {
    /** 歩き始めとみなす歩数と、その歩数を数える時間幅。家の中で数歩動いた程度では始まらない */
    const val START_STEPS = 20
    const val START_WINDOW_MS = 20_000L

    /** これだけ歩かなければ一時停止（測位の頻度を元に戻す） */
    const val PAUSE_AFTER_MS = 60_000L

    /** 最後の1歩からこれだけ経てば、そのアクティビティーは終わり */
    const val END_AFTER_MS = 180_000L

    /**
     * 歩数がこれ未満の自動の歩行は残さない（部屋の移動や駅の構内など）。
     * 時間・距離の下限は 1.5 から設定（[WalkCriteria]）。
     */
    const val KEEP_MIN_STEPS = 150

    /** 歩行中の測位間隔 */
    const val FAST_INTERVAL_MS = 5_000L

    /** 歩行中に途中経過（推移グラフ用のサンプル）を残す間隔 */
    const val SAMPLE_EVERY_MS = 10_000L

    /** 歩幅を出すのに要る歩数（これ未満の区間は歩幅を出さない） */
    const val STRIDE_MIN_STEPS = 20
    /** これより大きい歩幅は GPS の飛びとみなして捨てる */
    const val STRIDE_MAX_M = 2.5

    /** 距離の計算に使う測位の条件 */
    const val MAX_ACCURACY_M = 35.0
    const val MIN_SEGMENT_M = 10.0
    /** これより速い区間は乗り物とみなして距離に足さない（約25km/h） */
    const val MAX_SPEED_MPS = 7.0

    /** GPS が取れなかったときに歩数から距離を見積もる歩幅 */
    const val STRIDE_M = 0.7
}

enum class WalkState { IDLE, WALKING, PAUSED }

sealed interface WalkEvent {
    /** 新しいアクティビティーが始まった。startMs は最初の1歩の時刻 */
    data class Started(val startMs: Long) : WalkEvent

    /** 一時停止のあと、同じアクティビティーとして歩き出した */
    data object Resumed : WalkEvent

    /** しばらく歩いていない。アクティビティーはまだ閉じていない */
    data object Paused : WalkEvent

    /**
     * アクティビティーが終わった。endMs は最後の1歩の時刻
     * （手動の歩行と、手動で終えた歩行は「終えた時刻」）
     */
    data class Ended(
        val startMs: Long,
        val endMs: Long,
        val steps: Int,
        val manual: Boolean = false,
        /** 途中で立ち止まっていた（一時停止していた）時間の合計 */
        val pausedMs: Long = 0,
    ) : WalkEvent {
        val durationMs: Long get() = endMs - startMs

        /** 実際に歩いていた時間 */
        val activeMs: Long get() = (durationMs - pausedMs).coerceAtLeast(1)

        /**
         * 歩数の面で残す値打ちがあるか。手で始めた・終えたものは必ず残す。
         * 時間・距離・速度などの条件は [WalkQuality] で別に見る。
         */
        val worthKeeping: Boolean
            get() = manual || steps >= WalkRules.KEEP_MIN_STEPS
    }
}

/**
 * 歩数の流れから「歩き始め・一時停止・再開・終了」を割り出す。
 * 端末の API には触らないので、時刻と歩数を与えれば単体テストで動きを確かめられる。
 * 時刻はすべてミリ秒（壁時計）。
 */
class WalkDetector {
    var state: WalkState = WalkState.IDLE
        private set

    /** 現在のアクティビティーの最初の1歩 */
    var startMs: Long = 0
        private set

    /** 現在のアクティビティーで最後に「歩行中」として数えた1歩 */
    var lastStepMs: Long = 0
        private set

    /** 現在のアクティビティーの歩数 */
    var steps: Int = 0
        private set

    /** 現在のアクティビティーで立ち止まっていた時間の合計 */
    var pausedMs: Long = 0
        private set

    /** 手動で始めた（または手動に切り替えた）歩行。自動では止まらない */
    var manual: Boolean = false
        private set

    /** false なら歩数が来ても自動では始めない（設定の「Detect walks」オフ） */
    var autoStart: Boolean = true

    // 止まっている（または一時停止中）ときに、歩き出しを見張る窓
    private val window = ArrayDeque<Pair<Long, Int>>()
    private var windowSteps = 0

    // 前のアクティビティーを閉じた時刻。遅れて届いた古い歩数で新しく始めないため
    private var closedAtMs: Long = Long.MIN_VALUE

    /** 歩数が届いた。センサーがまとめて届けることもあるので n 歩ずつ受ける */
    fun onSteps(tMs: Long, n: Int): List<WalkEvent> {
        if (n <= 0 || tMs <= closedAtMs) return emptyList()
        val out = ArrayList<WalkEvent>(2)
        out += tick(tMs)
        if (tMs <= closedAtMs) return out

        when (state) {
            WalkState.WALKING -> {
                steps += n
                if (tMs > lastStepMs) lastStepMs = tMs
            }
            WalkState.IDLE, WalkState.PAUSED -> {
                if (state == WalkState.IDLE && !autoStart) return out
                window.addLast(tMs to n)
                windowSteps += n
                while (window.isNotEmpty() && tMs - window.first().first > WalkRules.START_WINDOW_MS) {
                    windowSteps -= window.removeFirst().second
                }
                if (windowSteps >= WalkRules.START_STEPS) {
                    if (state == WalkState.IDLE) {
                        startMs = window.first().first
                        steps = windowSteps
                        pausedMs = 0
                        out += WalkEvent.Started(startMs)
                    } else {
                        steps += windowSteps
                        // 最後に歩いた1歩から、また歩き出した1歩目までが立ち止まっていた時間
                        pausedMs += (window.first().first - lastStepMs).coerceAtLeast(0)
                        out += WalkEvent.Resumed
                    }
                    state = WalkState.WALKING
                    lastStepMs = tMs
                    clearWindow()
                }
            }
        }
        return out
    }

    /** 歩数が来なくても時間で状態を進める。タイマーや測位のたびに呼ぶ */
    fun tick(nowMs: Long): List<WalkEvent> {
        if (manual) return emptyList()
        val out = ArrayList<WalkEvent>(2)
        if (state == WalkState.WALKING && nowMs - lastStepMs >= WalkRules.PAUSE_AFTER_MS) {
            state = WalkState.PAUSED
            clearWindow()
            out += WalkEvent.Paused
        }
        if (state == WalkState.PAUSED && nowMs - lastStepMs >= WalkRules.END_AFTER_MS) {
            out += close(lastStepMs)
        }
        return out
    }

    /**
     * 手動で歩行を始める。止まっていれば今から新しく始め、自動の歩行の途中なら
     * それを手動に切り替えて（終えるまで止まらないように）続ける。
     */
    fun manualStart(nowMs: Long): List<WalkEvent> {
        val out = ArrayList<WalkEvent>(1)
        when (state) {
            WalkState.IDLE -> {
                startMs = nowMs; lastStepMs = nowMs; steps = 0; pausedMs = 0
                state = WalkState.WALKING
                out += WalkEvent.Started(nowMs)
            }
            WalkState.PAUSED -> {
                pausedMs += (nowMs - lastStepMs).coerceAtLeast(0)
                state = WalkState.WALKING
                out += WalkEvent.Resumed
            }
            WalkState.WALKING -> Unit
        }
        manual = true
        clearWindow()
        return out
    }

    /** 手動で歩行を終える。終わりの時刻は押した時刻 */
    fun manualStop(nowMs: Long): WalkEvent.Ended? {
        if (state == WalkState.IDLE) return null
        manual = true
        return close(maxOf(nowMs, lastStepMs))
    }

    /** 今の歩行の終わりとして扱う時刻（途中経過の保存用） */
    fun currentEndMs(nowMs: Long): Long = if (manual) maxOf(nowMs, lastStepMs) else lastStepMs

    /** 記録の停止などで、途中のアクティビティーをその場で閉じる */
    fun finish(nowMs: Long = System.currentTimeMillis()): WalkEvent.Ended? =
        if (state == WalkState.IDLE) null else close(currentEndMs(nowMs))

    private fun close(endMs: Long): WalkEvent.Ended {
        val e = WalkEvent.Ended(startMs, endMs, steps, manual, pausedMs)
        closedAtMs = maxOf(lastStepMs, endMs)
        state = WalkState.IDLE
        startMs = 0; lastStepMs = 0; steps = 0; pausedMs = 0
        manual = false
        clearWindow()
        return e
    }

    private fun clearWindow() {
        window.clear()
        windowSteps = 0
    }
}

/** 距離計算用の1測位 */
data class Fix(val tMs: Long, val lat: Double, val lon: Double, val acc: Double?)

/**
 * 歩行中の測位から歩いた距離を積み上げる。
 *
 * 毎回の測位を素直に足すと、止まっているあいだの GPS のぶれまで距離になる。
 * そこで「基準点から MIN_SEGMENT_M 以上離れたら、その分を足して基準点を移す」方式にしている。
 * 精度の悪い測位は捨て、乗り物並みに速い区間は足さない。
 */
class WalkDistance {
    var meters: Double = 0.0
        private set

    /** 距離の計算に使えた測位の数 */
    var fixes: Int = 0
        private set

    private var anchor: Fix? = null

    fun reset() {
        meters = 0.0; fixes = 0; anchor = null
    }

    /** 一時停止のあいだの移動（乗り物など）を足さないよう、基準点だけ捨てる */
    fun breakTrail() {
        anchor = null
    }

    fun add(f: Fix) {
        if (f.acc != null && f.acc > WalkRules.MAX_ACCURACY_M) return
        val a = anchor
        if (a == null) {
            anchor = f; fixes++
            return
        }
        if (f.tMs <= a.tMs) return
        fixes++
        val d = Geo.distanceMeters(a.lat, a.lon, f.lat, f.lon)
        if (d < WalkRules.MIN_SEGMENT_M) return
        val sec = (f.tMs - a.tMs) / 1000.0
        if (d / sec <= WalkRules.MAX_SPEED_MPS) meters += d
        anchor = f
    }
}

/**
 * 歩行中は測位が速くなるが、保存と送信は今まで通りの間隔にそろえる。
 * 前回保存処理へ回してから設定間隔が経っていれば通す（測位時刻の揺れに1秒の余裕）。
 */
object SaveThrottle {
    fun pass(lastPassedMs: Long?, nowMs: Long, intervalSec: Int): Boolean =
        lastPassedMs == null || nowMs - lastPassedMs >= intervalSec * 1000L - 1000L

    /**
     * 保存・送信の間隔（秒）。歩行の途中（一時停止中も含む）は、設定の「歩行中の送信間隔」
     * まで広げる（1.6〜。歩行中は高精度の測位で毎回きっちり動きが出るため、普段の間隔のままだと多すぎた）。
     * @param walkUploadMin 0 なら普段と同じ
     */
    fun intervalSec(normalSec: Int, inWalk: Boolean, walkUploadMin: Int): Int =
        if (inWalk && walkUploadMin > 0) maxOf(normalSec, walkUploadMin * 60) else normalSec
}

/** 設定画面で選べる「歩行中の送信間隔」（分。0 = 普段と同じ） */
val WALK_UPLOAD_CHOICES = listOf(0, 2, 5, 10, 15, 30)

object WalkFormat {
    /** 「45 s」「19 min 05 s」「1 h 05 min」（日本語では「45秒」「19分05秒」「1時間05分」） */
    fun duration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val ja = com.usepocket.geologger.i18n.I18n.ja
        return when {
            s < 60 -> if (ja) "${s}秒" else "$s s"
            s < 3600 -> String.format(Locale.US, if (ja) "%d分%02d秒" else "%d min %02d s", s / 60, s % 60)
            else -> String.format(Locale.US, if (ja) "%d時間%02d分" else "%d h %02d min", s / 3600, (s % 3600) / 60)
        }
    }

    /** 歩幅「0.72 m」 */
    fun stride(m: Double?): String = m?.let { String.format(Locale.US, "%.2f m", it) } ?: "--"

    /** 1分あたりの歩数「112 /min」 */
    fun cadence(spm: Double?): String =
        spm?.let { String.format(Locale.US, "%.0f", it) + com.usepocket.geologger.i18n.tr(" /min", " 歩/分") } ?: "--"

    /** 平均速度（km/h）。時間が無ければ null */
    fun speedKmh(meters: Double, ms: Long): Double? =
        if (ms <= 0) null else meters / (ms / 1000.0) * 3.6

    fun speed(meters: Double, ms: Long): String =
        speedKmh(meters, ms)?.let { String.format(Locale.US, "%.1f km/h", it) } ?: "--"

    /**
     * 表示する距離。GPS がほとんど取れなかった（屋内・地下など）ときは歩数から見積もり、
     * 見積もりであることを second で返す。
     */
    fun distance(gpsMeters: Double, fixes: Int, steps: Int): Pair<Double, Boolean> =
        if (fixes < 3 && steps > 0) steps * WalkRules.STRIDE_M to true
        else gpsMeters to false
}

/** 日ごとのまとめ。walks はその日の古い順（1回目, 2回目, …） */
data class WalkDay(
    /** その日の 0 時（ローカル時刻、秒） */
    val dayStartSec: Long,
    val walks: List<com.usepocket.geologger.data.Walk>,
) {
    val totalMeters: Double
        get() = walks.sumOf { WalkFormat.distance(it.distM, it.fixes, it.steps).first }
    val totalMs: Long get() = walks.sumOf { it.durationMs }
    val totalSteps: Int get() = walks.sumOf { it.steps }
}

object WalkDays {
    /** その時刻を含む日の 0 時（ローカル時刻、秒） */
    fun dayStart(sec: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Long {
        val cal = java.util.Calendar.getInstance(zone)
        cal.timeInMillis = sec * 1000
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis / 1000
    }

    /** 歩き始めた日でまとめる。日は新しい順、日の中は古い順 */
    fun group(
        walks: List<com.usepocket.geologger.data.Walk>,
        zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
    ): List<WalkDay> =
        walks.groupBy { dayStart(it.startT, zone) }
            .map { (day, list) -> WalkDay(day, list.sortedBy { it.startT }) }
            .sortedByDescending { it.dayStartSec }
}

/**
 * 自動で見つけた歩行を残す条件（1.5 から設定で変えられる）。0 はその条件を使わない。
 * 既定値はユーザーと決めた値: 500m 以上・5 分以上、平均 3〜20km/h、歩幅 30cm〜2m、ピッチ 60歩/分以上。
 */
data class WalkCriteria(
    val minDistanceM: Int = 500,
    val minDurationMin: Int = 5,
    val minSpeedKmh: Int = 3,
    val maxSpeedKmh: Int = 20,
    val minStrideCm: Int = 30,
    val maxStrideCm: Int = 200,
    val minCadence: Int = 60,
) {
    companion object {
        val DEFAULT = WalkCriteria()

        // 設定画面で選べる値（0 = オフ）
        val DISTANCE_CHOICES = listOf(0, 200, 500, 1000, 2000)
        val DURATION_CHOICES = listOf(0, 2, 5, 10, 15)
        val MIN_SPEED_CHOICES = listOf(0, 2, 3, 4)
        val MAX_SPEED_CHOICES = listOf(10, 15, 20, 25, 0)
        val MIN_STRIDE_CHOICES = listOf(0, 20, 30, 40)
        val MAX_STRIDE_CHOICES = listOf(150, 200, 250, 0)
        val CADENCE_CHOICES = listOf(0, 40, 60, 80, 100)
    }
}

/**
 * 自動で見つけた歩行を残すかどうか（1.4〜、1.5 で条件を設定に）。
 * 乗り物の揺れ、手に持って振った、家の中をうろうろした、などを残さないため。
 * 速度とピッチは立ち止まっていた時間を除いて測る（信号待ちで平均が下がらないように）。
 * GPS がほとんど取れなかった歩行は距離が歩数からの見積もりなので、速度・歩幅では判断しない。
 * 手で始めた・終えた歩行には当てない。
 */
object WalkQuality {
    enum class Reason { TOO_SHORT_DISTANCE, TOO_SHORT_TIME, TOO_SLOW, TOO_FAST, STRIDE_SHORT, STRIDE_LONG, LOW_CADENCE }

    /**
     * 外れていればその理由、問題なければ null。
     * @param activeMs 立ち止まっていた時間を除いた歩行時間
     * @param durationMs 全体の時間（最低時間の判定に使う）。省略時は activeMs
     */
    fun check(
        distM: Double,
        fixes: Int,
        steps: Int,
        activeMs: Long,
        c: WalkCriteria = WalkCriteria.DEFAULT,
        durationMs: Long = activeMs,
    ): Reason? {
        val gps = fixes >= 3
        val shownDist = WalkFormat.distance(distM, fixes, steps).first
        if (c.minDurationMin > 0 && durationMs < c.minDurationMin * 60_000L) return Reason.TOO_SHORT_TIME
        if (c.minDistanceM > 0 && shownDist < c.minDistanceM) return Reason.TOO_SHORT_DISTANCE
        val min = activeMs / 60_000.0
        if (c.minCadence > 0 && (min <= 0 || steps / min < c.minCadence)) return Reason.LOW_CADENCE
        if (!gps) return null
        val kmh = distM / (activeMs.coerceAtLeast(1) / 1000.0) * 3.6
        if (c.minSpeedKmh > 0 && kmh < c.minSpeedKmh) return Reason.TOO_SLOW
        if (c.maxSpeedKmh > 0 && kmh > c.maxSpeedKmh) return Reason.TOO_FAST
        if (steps > 0) {
            val strideCm = distM / steps * 100
            if (c.minStrideCm > 0 && strideCm < c.minStrideCm) return Reason.STRIDE_SHORT
            if (c.maxStrideCm > 0 && strideCm > c.maxStrideCm) return Reason.STRIDE_LONG
        }
        return null
    }

    /** 保存済みの記録に当てる（立ち止まりの時間は残していないので、全体の時間で測る） */
    fun check(w: com.usepocket.geologger.data.Walk, c: WalkCriteria = WalkCriteria.DEFAULT): Reason? =
        if (w.manual) null else check(w.distM, w.fixes, w.steps, w.durationMs, c, w.durationMs)
}
