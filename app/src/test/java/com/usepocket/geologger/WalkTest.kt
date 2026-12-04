package com.usepocket.geologger

import com.usepocket.geologger.data.Walk
import com.usepocket.geologger.walk.Fix
import com.usepocket.geologger.walk.SaveThrottle
import com.usepocket.geologger.walk.WalkDays
import com.usepocket.geologger.walk.WalkDetector
import com.usepocket.geologger.walk.WalkDistance
import com.usepocket.geologger.walk.WalkEvent
import com.usepocket.geologger.walk.WalkFormat
import com.usepocket.geologger.walk.WalkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class WalkDetectorTest {
    init { com.usepocket.geologger.i18n.I18n.mode = "en" }


    private val t0 = 1_800_000_000_000L

    /** startMs から 0.5 秒ごとに n 歩。出来事をすべて返す */
    private fun WalkDetector.walk(startMs: Long, n: Int): List<WalkEvent> {
        val out = ArrayList<WalkEvent>()
        for (i in 0 until n) out += onSteps(startMs + i * 500L, 1)
        return out
    }

    @Test
    fun `数歩では歩き始めにならない`() {
        val d = WalkDetector()
        assertTrue(d.walk(t0, 15).isEmpty())
        assertEquals(WalkState.IDLE, d.state)
        // 間を空けた数歩ずつも、窓（20秒）からこぼれて足し合わされない
        assertTrue(d.walk(t0 + 60_000, 15).isEmpty())
        assertEquals(WalkState.IDLE, d.state)
    }

    @Test
    fun `20歩で歩き始め、開始時刻は最初の1歩`() {
        val d = WalkDetector()
        val ev = d.walk(t0, 20)
        assertEquals(listOf<WalkEvent>(WalkEvent.Started(t0)), ev)
        assertEquals(WalkState.WALKING, d.state)
        assertEquals(20, d.steps)
    }

    @Test
    fun `立ち止まると一時停止、3分で終わる`() {
        val d = WalkDetector()
        d.walk(t0, 400)                       // 200 秒歩く
        val last = t0 + 399 * 500L
        assertTrue(d.tick(last + 59_000).isEmpty())
        assertEquals(listOf<WalkEvent>(WalkEvent.Paused), d.tick(last + 60_000))
        assertTrue(d.tick(last + 170_000).isEmpty())
        val end = d.tick(last + 180_000)
        assertEquals(1, end.size)
        val e = end[0] as WalkEvent.Ended
        assertEquals(t0, e.startMs)
        assertEquals(last, e.endMs)
        assertEquals(400, e.steps)
        assertTrue(e.worthKeeping)
        assertEquals(WalkState.IDLE, d.state)
    }

    @Test
    fun `信号待ちのあと歩き出せば同じ1回のまま`() {
        val d = WalkDetector()
        d.walk(t0, 200)
        val last = t0 + 199 * 500L
        d.tick(last + 90_000)                 // 一時停止
        assertEquals(WalkState.PAUSED, d.state)
        val ev = d.walk(last + 100_000, 200)
        assertTrue(ev.contains(WalkEvent.Resumed))
        assertFalse(ev.any { it is WalkEvent.Started })
        assertEquals(400, d.steps)
        assertEquals(t0, d.startMs)
    }

    @Test
    fun `一時停止中のもぞもぞした数歩では再開も延長もしない`() {
        val d = WalkDetector()
        d.walk(t0, 300)
        val last = t0 + 299 * 500L
        d.tick(last + 60_000)
        d.walk(last + 100_000, 5)
        assertEquals(WalkState.PAUSED, d.state)
        val e = d.tick(last + 180_000).single() as WalkEvent.Ended
        assertEquals(last, e.endMs)
        assertEquals(300, e.steps)
    }

    @Test
    fun `短い歩行は残さない`() {
        val d = WalkDetector()
        d.walk(t0, 60)                        // 30 秒
        val e = d.finish()!!
        assertFalse(e.worthKeeping)
        assertNull(d.finish())
    }

    @Test
    fun `まとめて届いた歩数も数える`() {
        val d = WalkDetector()
        assertEquals(listOf<WalkEvent>(WalkEvent.Started(t0)), d.onSteps(t0, 25))
        d.onSteps(t0 + 10_000, 20)
        assertEquals(45, d.steps)
    }

    @Test
    fun `閉じたあとに遅れて届いた古い歩数で始め直さない`() {
        val d = WalkDetector()
        d.walk(t0, 300)
        val last = t0 + 299 * 500L
        d.tick(last + 200_000)
        assertEquals(WalkState.IDLE, d.state)
        assertTrue(d.onSteps(last - 1000, 30).isEmpty())
        assertEquals(WalkState.IDLE, d.state)
    }
}

class WalkDistanceTest {
    init { com.usepocket.geologger.i18n.I18n.mode = "en" }


    private val t0 = 1_800_000_000_000L

    @Test
    fun `まっすぐ歩けば距離が合う`() {
        val w = WalkDistance()
        // 緯度 0.0001 度 ≒ 11.1m を 5 秒ごと（約 8km/h）に 100 回 → 約 1.11km
        for (i in 0..100) w.add(Fix(t0 + i * 5000L, 35.0 + i * 0.0001, 139.0, 8.0))
        assertEquals(1112.0, w.meters, 15.0)
        assertEquals(101, w.fixes)
    }

    @Test
    fun `立ち止まっているあいだのぶれは足さない`() {
        val w = WalkDistance()
        val jitter = listOf(0.0, 0.00003, -0.00002, 0.00004, -0.00003, 0.00001)
        for (i in 0 until 120) {
            val j = jitter[i % jitter.size]
            w.add(Fix(t0 + i * 5000L, 35.0 + j, 139.0 - j, 10.0))
        }
        assertEquals(0.0, w.meters, 0.001)
    }

    @Test
    fun `精度の悪い測位は使わない`() {
        val w = WalkDistance()
        w.add(Fix(t0, 35.0, 139.0, 5.0))
        w.add(Fix(t0 + 5000, 35.001, 139.0, 80.0))   // 111m 飛んだ測位だが ±80m
        assertEquals(0.0, w.meters, 0.001)
        assertEquals(1, w.fixes)
    }

    @Test
    fun `乗り物並みの速さの区間は足さない`() {
        val w = WalkDistance()
        w.add(Fix(t0, 35.0, 139.0, 5.0))
        w.add(Fix(t0 + 5000, 35.001, 139.0, 5.0))    // 5 秒で 111m = 80km/h
        assertEquals(0.0, w.meters, 0.001)
        w.add(Fix(t0 + 10_000, 35.0010, 139.0002, 5.0)) // そこから歩く（約18m）
        assertTrue(w.meters > 5)
    }

    @Test
    fun `区切ったあとは離れた場所から数え直す`() {
        val w = WalkDistance()
        w.add(Fix(t0, 35.0, 139.0, 5.0))
        w.add(Fix(t0 + 60_000, 35.0005, 139.0, 5.0))  // 55m
        val before = w.meters
        w.breakTrail()
        w.add(Fix(t0 + 600_000, 35.02, 139.0, 5.0))   // 電車で 2km 先へ
        assertEquals(before, w.meters, 0.001)
    }
}

class WalkMiscTest {
    init { com.usepocket.geologger.i18n.I18n.mode = "en" }


    @Test
    fun `歩行中も保存は設定間隔ごと`() {
        assertTrue(SaveThrottle.pass(null, 1_000, 60))
        assertFalse(SaveThrottle.pass(0, 30_000, 60))
        assertFalse(SaveThrottle.pass(0, 58_000, 60))
        assertTrue(SaveThrottle.pass(0, 59_000, 60))    // 測位時刻の揺れに1秒の余裕
        assertTrue(SaveThrottle.pass(0, 65_000, 60))
    }

    @Test
    fun `歩行中はサーバーへ送る間隔を広げる`() {
        // 普段 60 秒、歩行中 5 分
        assertEquals(60, SaveThrottle.intervalSec(60, inWalk = false, walkUploadMin = 5))
        assertEquals(300, SaveThrottle.intervalSec(60, inWalk = true, walkUploadMin = 5))
        // 「普段と同じ」
        assertEquals(60, SaveThrottle.intervalSec(60, inWalk = true, walkUploadMin = 0))
        // 普段の間隔のほうが長ければそちら
        assertEquals(900, SaveThrottle.intervalSec(900, inWalk = true, walkUploadMin = 5))
        // 5 秒ごとの測位を 10 分流しても、通るのは 5 分ごとの 3 回（最初・5 分・10 分）
        var last: Long? = null
        var passed = 0
        for (t in 0..600_000L step 5_000L) {
            if (SaveThrottle.pass(last, t, SaveThrottle.intervalSec(60, true, 5))) { passed++; last = t }
        }
        assertEquals(3, passed)
    }

    @Test
    fun `時間と速度の書式`() {
        assertEquals("45 s", WalkFormat.duration(45_000))
        assertEquals("19 min 05 s", WalkFormat.duration((19 * 60 + 5) * 1000L))
        assertEquals("1 h 05 min", WalkFormat.duration((3600 + 5 * 60 + 30) * 1000L))
        // 1km を 15 分 = 4.0 km/h
        assertEquals("4.0 km/h", WalkFormat.speed(1000.0, 15 * 60_000L))
        assertEquals("--", WalkFormat.speed(1000.0, 0))
    }

    @Test
    fun `GPS が取れないときは歩数から見積もる`() {
        assertEquals(1000.0 to false, WalkFormat.distance(1000.0, 50, 1400))
        val (m, est) = WalkFormat.distance(0.0, 0, 1000)
        assertTrue(est)
        assertEquals(700.0, m, 0.001)
    }

    @Test
    fun `日ごとにまとめ、日の中は古い順`() {
        val tz = TimeZone.getTimeZone("Asia/Tokyo")
        // 2027-01-15 00:00 JST
        val day = 1_799_938_800L
        fun w(id: Long, start: Long, mins: Int, dist: Double) =
            Walk(id, start, start + mins * 60, mins * 100, dist, 20, true)
        val list = listOf(
            w(3, day + 18 * 3600, 20, 2000.0),
            w(1, day + 7 * 3600, 10, 1000.0),
            w(2, day + 12 * 3600, 15, 1500.0),
            w(9, day - 3600, 30, 3000.0),        // 前日の 23 時
        )
        val g = WalkDays.group(list, tz)
        assertEquals(2, g.size)
        assertEquals(day, g[0].dayStartSec)
        assertEquals(listOf(1L, 2L, 3L), g[0].walks.map { it.id })
        assertEquals(4500.0, g[0].totalMeters, 0.001)
        assertEquals(45 * 60_000L, g[0].totalMs)
        assertEquals(day - 86400, g[1].dayStartSec)
    }
}
