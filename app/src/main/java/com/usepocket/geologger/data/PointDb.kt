package com.usepocket.geologger.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** 1測位。acc / alt / spd は端末が返さないことがあるので null を許す。 */
data class Point(
    val id: Long,
    val t: Long,
    val lat: Double,
    val lon: Double,
    val acc: Double? = null,
    val alt: Double? = null,
    val spd: Double? = null,
    val sent: Int = 0,
)

/**
 * 歩行アクティビティー1回分。時刻は秒。
 * done = 0 は歩行中（または前回アプリが落ちて閉じ損ねたもの）。
 */
data class Walk(
    val id: Long,
    val startT: Long,
    val endT: Long,
    val steps: Int,
    val distM: Double,
    val fixes: Int,
    val done: Boolean,
    /** 画面のボタンで始めた・終えた歩行 */
    val manual: Boolean = false,
) {
    val durationMs: Long get() = (endT - startT) * 1000
}

data class Stats(
    val total: Int,
    val sent: Int,
    val unsent: Int,
    val firstT: Long?,
    val lastT: Long?,
)

/**
 * SQLite による蓄積。点数が数十万件になっても耐えるよう、
 * 「保存先」と「送信キュー」を1つのテーブルで兼ねている（sent 列で区別）。
 *
 * sent: 0 = 未送信 / 1 = 送信済み / 2 = 送信中（クラッシュ時は起動時に 0 へ戻す）
 */
class PointDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "geologger.db", null, 5) {

    companion object {
        @Volatile
        private var instance: PointDb? = null

        fun get(context: Context): PointDb =
            instance ?: synchronized(this) {
                instance ?: PointDb(context).also {
                    instance = it
                    // 前回の送信中にアプリが落ちた場合の取りこぼしを戻す
                    it.writableDatabase.execSQL("UPDATE points SET sent = 0 WHERE sent = 2")
                }
            }

        private const val COLS = "id, t, lat, lon, acc, alt, spd, sent"
        private const val WALK_COLS = "id, start_t, end_t, steps, dist_m, fixes, done, manual"
    }

    override fun onConfigure(db: SQLiteDatabase) {
        // 書き込みと読み出しが競合しにくくなる。記録中に一覧を開いても固まらない
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE points (
              id   INTEGER PRIMARY KEY AUTOINCREMENT,
              t    INTEGER NOT NULL,
              lat  REAL    NOT NULL,
              lon  REAL    NOT NULL,
              acc  REAL,
              alt  REAL,
              spd  REAL,
              sent INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_points_t ON points(t)")
        db.execSQL("CREATE INDEX idx_points_sent ON points(sent)")
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY NOT NULL, value TEXT)")
        createWalks(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 1 → 2: 歩行アクティビティーの表を追加（1.2）。points には手を付けない
        // 2 → 3: 手動フラグと、推移グラフ用のサンプル表を追加（1.3）
        // 3 → 4: 歩行中の詳しい軌跡の表を追加（1.6）
        if (oldVersion < 2) {
            createWalks(db)
        } else {
            if (oldVersion < 3) {
                db.execSQL("ALTER TABLE walks ADD COLUMN manual INTEGER NOT NULL DEFAULT 0")
                createSamples(db)
            }
            if (oldVersion < 4) createTrack(db)
        }
        // 4 → 5: 1分ごとの歩数と、歩数センサーを聞いていた区間（1.8）
        if (oldVersion < 5) createSteps(db)
    }

    /**
     * 歩行アクティビティー。サーバーへは送らない、端末の中だけの記録。
     * points とは独立していて、点を消してもこちらは残る。
     */
    private fun createWalks(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS walks (
              id      INTEGER PRIMARY KEY AUTOINCREMENT,
              start_t INTEGER NOT NULL,
              end_t   INTEGER NOT NULL,
              steps   INTEGER NOT NULL DEFAULT 0,
              dist_m  REAL    NOT NULL DEFAULT 0,
              fixes   INTEGER NOT NULL DEFAULT 0,
              done    INTEGER NOT NULL DEFAULT 0,
              manual  INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_walks_start ON walks(start_t)")
        createSamples(db)
        createTrack(db)
        createSteps(db)
    }

    /**
     * 1分ごとの歩数（t = 分の先頭の秒）と、歩数センサーを聞いていた区間（1.8〜）。
     * 歩行タブの「直近3時間の歩数」に使う。サーバーへは送らない。7日より古いものは消す。
     */
    private fun createSteps(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS step_minutes (t INTEGER PRIMARY KEY, steps INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS step_monitor (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "start_t INTEGER NOT NULL, end_t INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_step_monitor ON step_monitor(end_t)")
    }

    /**
     * 歩行中の詳しい軌跡（約5秒ごとの測位）。アプリの地図に描くためだけのもので、サーバーへは送らない。
     * サーバーへ送る点（points）は、歩行中は設定の間隔まで間引く。
     */
    private fun createTrack(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS walk_track (
              walk_id INTEGER NOT NULL,
              t       INTEGER NOT NULL,
              lat     REAL    NOT NULL,
              lon     REAL    NOT NULL,
              acc     REAL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_walk_track ON walk_track(walk_id, t)")
    }

    /** 歩行中の途中経過（距離・歩数の累計）。速度・歩幅の推移グラフに使う */
    private fun createSamples(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS walk_samples (
              walk_id INTEGER NOT NULL,
              t       INTEGER NOT NULL,
              dist_m  REAL    NOT NULL,
              steps   INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_walk_samples ON walk_samples(walk_id, t)")
    }

    // -------------------------------------------------------------- 記録

    fun insert(t: Long, lat: Double, lon: Double, acc: Double?, alt: Double?, spd: Double?): Long {
        val v = ContentValues().apply {
            put("t", t); put("lat", lat); put("lon", lon)
            if (acc != null) put("acc", acc) else putNull("acc")
            if (alt != null) put("alt", alt) else putNull("alt")
            if (spd != null) put("spd", spd) else putNull("spd")
            put("sent", 0)
        }
        return writableDatabase.insert("points", null, v)
    }

    /** 直近に記録した点。移動判定の基準に使う。 */
    fun lastPoint(): Point? = query("SELECT $COLS FROM points ORDER BY id DESC LIMIT 1").firstOrNull()

    // -------------------------------------------------------- 送信キュー

    /**
     * 未送信のうち古い順に limit 件を「送信中」にして返す。
     * 取得と印付けを1トランザクションで行うので、画面側とサービスが同時に走っても
     * 同じ点を二重に送らない。
     */
    fun claimUnsent(limit: Int): List<Point> {
        val db = writableDatabase
        db.beginTransaction()
        return try {
            val rows = query("SELECT $COLS FROM points WHERE sent = 0 ORDER BY id ASC LIMIT $limit")
            if (rows.isNotEmpty()) {
                db.execSQL("UPDATE points SET sent = 2 WHERE id IN (${rows.joinToString(",") { it.id.toString() }})")
            }
            db.setTransactionSuccessful()
            rows
        } finally {
            db.endTransaction()
        }
    }

    fun markSent(ids: List<Long>) = setSent(ids, 1)

    /** 送信に失敗した点を未送信へ戻す。 */
    fun releaseClaim(ids: List<Long>) = setSent(ids, 0)

    private fun setSent(ids: List<Long>, value: Int) {
        if (ids.isEmpty()) return
        writableDatabase.execSQL(
            "UPDATE points SET sent = $value WHERE id IN (${ids.joinToString(",")})"
        )
    }

    fun unsentCount(): Int = scalar("SELECT COUNT(*) FROM points WHERE sent != 1")

    // -------------------------------------------------------- 読み出し

    /** 一覧・地図用。新しい順に取る。 */
    fun recent(limit: Int, sinceSec: Long? = null): List<Point> =
        if (sinceSec != null) {
            query("SELECT $COLS FROM points WHERE t >= $sinceSec ORDER BY t DESC LIMIT $limit")
        } else {
            query("SELECT $COLS FROM points ORDER BY t DESC LIMIT $limit")
        }

    /** エクスポート用のページング。id 順に少しずつ取り出す。 */
    fun page(afterId: Long, limit: Int, sinceSec: Long?, unsentOnly: Boolean): List<Point> {
        val where = StringBuilder("id > $afterId")
        if (sinceSec != null) where.append(" AND t >= $sinceSec")
        if (unsentOnly) where.append(" AND sent != 1")
        return query("SELECT $COLS FROM points WHERE $where ORDER BY id ASC LIMIT $limit")
    }

    fun stats(): Stats {
        readableDatabase.rawQuery(
            "SELECT COUNT(*), SUM(CASE WHEN sent = 1 THEN 1 ELSE 0 END), MIN(t), MAX(t) FROM points",
            null
        ).use { c ->
            if (!c.moveToFirst()) return Stats(0, 0, 0, null, null)
            val total = c.getInt(0)
            val sent = if (c.isNull(1)) 0 else c.getInt(1)
            val first = if (c.isNull(2)) null else c.getLong(2)
            val last = if (c.isNull(3)) null else c.getLong(3)
            return Stats(total, sent, total - sent, first, last)
        }
    }

    fun countFor(sinceSec: Long?, unsentOnly: Boolean): Int {
        val conds = ArrayList<String>()
        if (sinceSec != null) conds += "t >= $sinceSec"
        if (unsentOnly) conds += "sent != 1"
        val where = if (conds.isEmpty()) "" else " WHERE ${conds.joinToString(" AND ")}"
        return scalar("SELECT COUNT(*) FROM points$where")
    }

    // ------------------------------------------------------ 削除・メタ

    /** 送信済みのうち、指定日数より古いものを削除。容量の手入れ用。 */
    fun deleteSentOlderThan(days: Int): Int {
        val cutoff = System.currentTimeMillis() / 1000 - days * 86400L
        val n = writableDatabase.delete("points", "sent = 1 AND t < ?", arrayOf(cutoff.toString()))
        writableDatabase.execSQL("VACUUM")
        return n
    }

    /** 全消去。未送信ぶんも含めて消えるので、画面側で確認を取ってから呼ぶ。 */
    fun deleteAll(): Int {
        val n = writableDatabase.delete("points", null, null)
        writableDatabase.execSQL("VACUUM")
        return n
    }

    // -------------------------------------------------- 歩行アクティビティー

    private fun walkValues(
        startT: Long, endT: Long, steps: Int, distM: Double, fixes: Int, done: Boolean, manual: Boolean,
    ) = ContentValues().apply {
        put("start_t", startT); put("end_t", endT); put("steps", steps)
        put("dist_m", distM); put("fixes", fixes); put("done", if (done) 1 else 0)
        put("manual", if (manual) 1 else 0)
    }

    fun walkInsert(startT: Long, endT: Long, steps: Int, distM: Double, fixes: Int, manual: Boolean): Long =
        writableDatabase.insert("walks", null, walkValues(startT, endT, steps, distM, fixes, false, manual))

    fun walkUpdate(
        id: Long, startT: Long, endT: Long, steps: Int, distM: Double, fixes: Int, done: Boolean, manual: Boolean,
    ) {
        writableDatabase.update(
            "walks", walkValues(startT, endT, steps, distM, fixes, done, manual), "id = ?", arrayOf(id.toString())
        )
    }

    /** 歩行1回を、その途中経過ごと消す */
    fun walkDelete(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("walk_samples", "walk_id = ?", arrayOf(id.toString()))
            db.delete("walk_track", "walk_id = ?", arrayOf(id.toString()))
            db.delete("walks", "id = ?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun walkSample(walkId: Long, t: Long, distM: Double, steps: Int) {
        writableDatabase.insert("walk_samples", null, ContentValues().apply {
            put("walk_id", walkId); put("t", t); put("dist_m", distM); put("steps", steps)
        })
    }

    fun walkSamples(walkId: Long): List<com.usepocket.geologger.walk.WalkSample> =
        readableDatabase.rawQuery(
            "SELECT t, dist_m, steps FROM walk_samples WHERE walk_id = ? ORDER BY t",
            arrayOf(walkId.toString())
        ).use { c ->
            val out = ArrayList<com.usepocket.geologger.walk.WalkSample>(c.count)
            while (c.moveToNext()) out += com.usepocket.geologger.walk.WalkSample(c.getLong(0), c.getDouble(1), c.getInt(2))
            out
        }

    // -------------------------------------------------- 1分ごとの歩数

    /** 分ごとの歩数を足し込む（Android 8 の SQLite は UPSERT が無いので UPDATE してから INSERT） */
    fun stepAdd(minutes: Map<Long, Int>) {
        if (minutes.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((t, n) in minutes) {
                val st = db.compileStatement("UPDATE step_minutes SET steps = steps + ? WHERE t = ?")
                st.bindLong(1, n.toLong()); st.bindLong(2, t)
                if (st.executeUpdateDelete() == 0) {
                    db.insert("step_minutes", null, ContentValues().apply { put("t", t); put("steps", n) })
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun stepMinutesSince(sinceSec: Long): Map<Long, Int> =
        readableDatabase.rawQuery(
            "SELECT t, steps FROM step_minutes WHERE t >= ? ORDER BY t", arrayOf(sinceSec.toString())
        ).use { c ->
            val out = LinkedHashMap<Long, Int>()
            while (c.moveToNext()) out[c.getLong(0)] = c.getInt(1)
            out
        }

    /** 計測区間を始める。id を返す */
    fun monitorStart(nowSec: Long): Long =
        writableDatabase.insert("step_monitor", null, ContentValues().apply { put("start_t", nowSec); put("end_t", nowSec) })

    /** 計測区間の終わりを延ばす（センサーを聞いている間、1分おき・歩数が届くたびに呼ぶ） */
    fun monitorTouch(id: Long, nowSec: Long) {
        writableDatabase.execSQL("UPDATE step_monitor SET end_t = MAX(end_t, ?) WHERE id = ?", arrayOf(nowSec, id))
    }

    fun monitorSpansSince(sinceSec: Long): List<Pair<Long, Long>> =
        readableDatabase.rawQuery(
            "SELECT start_t, end_t FROM step_monitor WHERE end_t >= ? ORDER BY start_t", arrayOf(sinceSec.toString())
        ).use { c ->
            val out = ArrayList<Pair<Long, Long>>()
            while (c.moveToNext()) out += c.getLong(0) to c.getLong(1)
            out
        }

    /** 7日より古い歩数と計測区間を消す */
    fun stepPrune(nowSec: Long) {
        val cut = nowSec - 7 * 86400
        writableDatabase.execSQL("DELETE FROM step_minutes WHERE t < $cut")
        writableDatabase.execSQL("DELETE FROM step_monitor WHERE end_t < $cut")
    }

    fun walkTrackAdd(walkId: Long, t: Long, lat: Double, lon: Double, acc: Double?) {
        writableDatabase.insert("walk_track", null, ContentValues().apply {
            put("walk_id", walkId); put("t", t); put("lat", lat); put("lon", lon)
            if (acc != null) put("acc", acc)
        })
    }

    /** 歩行1回の詳しい軌跡（時刻順） */
    fun walkTrack(walkId: Long): List<Point> =
        readableDatabase.rawQuery(
            "SELECT rowid, t, lat, lon, acc FROM walk_track WHERE walk_id = ? ORDER BY t",
            arrayOf(walkId.toString())
        ).use { c ->
            val out = ArrayList<Point>(c.count)
            while (c.moveToNext()) {
                out += Point(c.getLong(0), c.getLong(1), c.getDouble(2), c.getDouble(3),
                    if (c.isNull(4)) null else c.getDouble(4))
            }
            out
        }

    /** 期間内に保存した点（1.6 より前の歩行は詳しい軌跡が無いので、これで代わりに描く） */
    fun pointsBetween(fromSec: Long, toSec: Long): List<Point> =
        query("SELECT $COLS FROM points WHERE t >= $fromSec AND t <= $toSec ORDER BY t")

    fun walkGet(id: Long): Walk? =
        readableDatabase.rawQuery("SELECT $WALK_COLS FROM walks WHERE id = ?", arrayOf(id.toString()))
            .use { c -> if (c.moveToFirst()) readWalk(c) else null }

    private fun readWalk(c: android.database.Cursor) = Walk(
        id = c.getLong(0), startT = c.getLong(1), endT = c.getLong(2),
        steps = c.getInt(3), distM = c.getDouble(4), fixes = c.getInt(5),
        done = c.getInt(6) == 1, manual = c.getInt(7) == 1,
    )

    /**
     * 前回アプリが落ちて閉じ損ねた歩行を閉じる。最後に保存できたところまでを1回とし、
     * 短すぎるものは消す。サービスの起動時に、新しい歩行を始める前に呼ぶ。
     */
    fun walkCloseOpen(minDurationSec: Long, minSteps: Int) {
        val db = writableDatabase
        db.execSQL(
            "DELETE FROM walks WHERE done = 0 AND manual = 0 AND " +
                "(end_t - start_t < $minDurationSec OR steps < $minSteps)"
        )
        db.execSQL("UPDATE walks SET done = 1 WHERE done = 0")
        db.execSQL("DELETE FROM walk_samples WHERE walk_id NOT IN (SELECT id FROM walks)")
        db.execSQL("DELETE FROM walk_track WHERE walk_id NOT IN (SELECT id FROM walks)")
    }

    /** 途中経過（推移グラフ用）が残っている歩行の id */
    fun walkIdsWithSamples(): Set<Long> =
        readableDatabase.rawQuery("SELECT DISTINCT walk_id FROM walk_samples", null).use { c ->
            val out = HashSet<Long>(c.count)
            while (c.moveToNext()) out += c.getLong(0)
            out
        }

    /** 終わった自動の歩行すべて（基準に合わない古い記録の掃除用） */
    fun walksAutoDone(): List<Walk> =
        readableDatabase.rawQuery(
            "SELECT $WALK_COLS FROM walks WHERE done = 1 AND manual = 0", null
        ).use { c ->
            val out = ArrayList<Walk>(c.count)
            while (c.moveToNext()) out += readWalk(c)
            out
        }

    /** まとめて消す（途中経過ごと） */
    fun walkDeleteAll(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (id in ids) {
                db.delete("walk_samples", "walk_id = ?", arrayOf(id.toString()))
                db.delete("walk_track", "walk_id = ?", arrayOf(id.toString()))
                db.delete("walks", "id = ?", arrayOf(id.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** 指定時刻以降に始まった歩行。新しい順 */
    fun walksSince(sinceSec: Long, limit: Int = 500): List<Walk> =
        readableDatabase.rawQuery(
            "SELECT $WALK_COLS FROM walks WHERE start_t >= ? ORDER BY start_t DESC LIMIT $limit",
            arrayOf(sinceSec.toString())
        ).use { c ->
            val out = ArrayList<Walk>(c.count)
            while (c.moveToNext()) out += readWalk(c)
            out
        }

    fun getMeta(key: String): String? =
        readableDatabase.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }

    fun setMeta(key: String, value: String?) {
        val v = ContentValues().apply {
            put("key", key)
            if (value != null) put("value", value) else putNull("value")
        }
        writableDatabase.insertWithOnConflict("meta", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // ---------------------------------------------------------- 内部

    private fun scalar(sql: String): Int =
        readableDatabase.rawQuery(sql, null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    private fun query(sql: String): List<Point> =
        readableDatabase.rawQuery(sql, null).use { c ->
            val out = ArrayList<Point>(c.count)
            while (c.moveToNext()) out += c.toPoint()
            out
        }

    private fun Cursor.toPoint() = Point(
        id = getLong(0),
        t = getLong(1),
        lat = getDouble(2),
        lon = getDouble(3),
        acc = if (isNull(4)) null else getDouble(4),
        alt = if (isNull(5)) null else getDouble(5),
        spd = if (isNull(6)) null else getDouble(6),
        sent = getInt(7),
    )
}
