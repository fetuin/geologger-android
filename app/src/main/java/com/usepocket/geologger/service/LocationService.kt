package com.usepocket.geologger.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.media.AudioAttributes
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.usepocket.geologger.MainActivity
import com.usepocket.geologger.R
import com.usepocket.geologger.data.PointDb
import com.usepocket.geologger.data.Prefs
import com.usepocket.geologger.geo.Geo
import com.usepocket.geologger.i18n.I18n
import com.usepocket.geologger.i18n.tr
import com.usepocket.geologger.geo.LatLon
import com.usepocket.geologger.net.Uploader
import com.usepocket.geologger.walk.Fix
import com.usepocket.geologger.walk.SaveThrottle
import com.usepocket.geologger.walk.StepSource
import com.usepocket.geologger.walk.StepAccumulator
import com.usepocket.geologger.walk.WalkDetector
import com.usepocket.geologger.walk.WalkDistance
import com.usepocket.geologger.walk.WalkEvent
import com.usepocket.geologger.walk.WalkFormat
import com.usepocket.geologger.walk.WalkQuality
import com.usepocket.geologger.walk.WalkRules
import com.usepocket.geologger.walk.WalkState
import java.util.concurrent.Executors

/**
 * 位置を記録し続ける前景サービス。
 *
 * Google Play 開発者サービスは使わず、プラットフォームの LocationManager で済ませている。
 * 依存が増えず、GMS の無い端末でも動く。Android 12 以降は FUSED_PROVIDER を使い、
 * それ未満では GPS と NETWORK の両方を受けて精度の良いほうを採用する。
 *
 * 1.2 から歩数センサーで歩行も見張る。歩いているあいだだけ測位を速め（5秒ごと）、
 * その測位で歩いた距離を測って「歩行アクティビティー」として端末に残す。
 * 保存とサーバー送信は歩行と関係なく今まで通りの間隔のまま（SaveThrottle で間引く）。
 */
class LocationService : Service(), LocationListener {

    companion object {
        private const val TAG = "GeoLogger/Service"
        private const val CHANNEL_ID = "recording"
        private const val NOTIFY_ID = 1

        const val ACTION_START = "com.usepocket.geologger.START"
        const val ACTION_STOP = "com.usepocket.geologger.STOP"
        /** 設定が変わったときに間隔を入れ直すため */
        const val ACTION_RECONFIGURE = "com.usepocket.geologger.RECONFIGURE"
        /** 画面の「Start walk」「End walk」 */
        const val ACTION_WALK_START = "com.usepocket.geologger.WALK_START"
        const val ACTION_WALK_STOP = "com.usepocket.geologger.WALK_STOP"

        /** 画面側が記録件数の変化を知るためのブロードキャスト */
        const val BROADCAST_POINT = "com.usepocket.geologger.POINT_RECORDED"

        /** 歩行の状態や記録が変わったときのブロードキャスト */
        const val BROADCAST_WALK = "com.usepocket.geologger.WALK_CHANGED"

        /** 1分ごとの歩数を DB に書き終えたときのブロードキャスト（1.8.1〜。歩数が 0 の分も毎分送る） */
        const val BROADCAST_STEPS = "com.usepocket.geologger.STEPS_SAVED"

        /** 歩行中に途中経過を DB へ書く間隔（推移グラフのサンプルも兼ねる）。落ちてもここまでは残る */
        private const val WALK_SAVE_EVERY_MS = WalkRules.SAMPLE_EVERY_MS
        private const val WALK_TICK_MS = 10_000L

        /**
         * 画面に出す歩行検知の状態。
         * off / no-permission / no-sensor / idle / walking / paused / manual
         */
        @Volatile
        var walkStatus: String = "off"
            private set

        /**
         * サービスが今このプロセスで動いているか。
         * プロセスごと落とされると false に戻るので、「設定では記録中なのに
         * 実際は動いていない」状態を画面側で見分けられる。
         */
        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * 記録を始める。
         * Android 12 以降は背景から前景サービスを開始できない場面があり、
         * そこでは例外が飛ぶ。落とさずに false を返して、呼び出し側に任せる。
         */
        fun start(context: Context): Boolean {
            val i = Intent(context, LocationService::class.java).setAction(ACTION_START)
            return try {
                ContextCompat.startForegroundService(context, i)
                true
            } catch (e: Exception) {
                Log.w(TAG, "前景サービスを開始できなかった", e)
                PointDb.get(context).setMeta("lastTrackError", e.message ?: e.toString())
                false
            }
        }

        fun stop(context: Context) {
            try {
                context.startService(
                    Intent(context, LocationService::class.java).setAction(ACTION_STOP)
                )
            } catch (e: Exception) {
                Log.w(TAG, "停止の指示を送れなかった", e)
            }
        }

        /** 歩行を手で始める・終える。記録中（サービスが動いている）ときだけ意味がある */
        fun walkStart(context: Context) = sendWalk(context, ACTION_WALK_START)
        fun walkStop(context: Context) = sendWalk(context, ACTION_WALK_STOP)

        private fun sendWalk(context: Context, action: String) {
            if (!isRunning) return
            try {
                context.startService(Intent(context, LocationService::class.java).setAction(action))
            } catch (e: Exception) {
                Log.w(TAG, "歩行の指示を送れなかった", e)
            }
        }

        fun reconfigure(context: Context) {
            if (Prefs.isTracking(context)) {
                context.startService(
                    Intent(context, LocationService::class.java).setAction(ACTION_RECONFIGURE)
                )
            }
        }
    }

    // DB と通信はメインスレッドで触らない。1本の直列実行にして順序も担保する
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var lm: LocationManager
    private var listening = false
    private var storedCount = 0
    private var lastText = ""

    // ---- 歩行（ここの変数はすべてメインスレッドで触る）
    private val main = Handler(Looper.getMainLooper())
    private var steps: StepSource? = null
    private val detector = WalkDetector()
    private val walkDist = WalkDistance()
    /** 歩行中は測位を速めている */
    private var fast = false
    /** 前回、保存処理へ回した時刻（elapsedRealtime）。歩行中の間引きに使う */
    private var lastPassedAt: Long? = null
    private var lastWalkSaveAt = 0L
    /** 停止処理中。消したはずの通知を出し直したり、測位を登録し直したりしない */
    private var stopping = false
    // DB 上の行 id はワーカースレッドだけが触る
    private var walkRowId: Long? = null

    // ---- 1分ごとの歩数（1.8〜）。monitorId はワーカースレッドだけが触る
    private val stepAcc = StepAccumulator()
    private var monitoring = false
    private var monitorId: Long? = null
    private var lastPruneAt = 0L
    private val stepTicker = object : Runnable {
        override fun run() {
            flushSteps()
            if (monitoring) main.postDelayed(this, 60_000L)
        }
    }

    // ---- 音声案内（1.8〜）
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val ttsQueue = ArrayList<String>()

    private val walkTicker = object : Runnable {
        override fun run() {
            handleWalk(detector.tick(System.currentTimeMillis()))
            if (detector.state != WalkState.IDLE) main.postDelayed(this, WALK_TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        I18n.mode = Prefs.load(this).lang
        lastText = tr("Waiting for a fix…", "位置を取得しています…")
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        createChannel()
        // 前回落ちたときに閉じ損ねた歩行を先に片付ける（新しい歩行より前に走る）
        worker.execute {
            runCatching {
                PointDb.get(this).walkCloseOpen(
                    Prefs.load(this).walkCriteria.minDurationMin * 60L, WalkRules.KEEP_MIN_STEPS
                )
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopping = true
                stopSteps()
                stopListening()
                Prefs.setTracking(this, false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_WALK_START, ACTION_WALK_STOP -> {
                // 記録していないのに届いたら（普通は起きない）何もせず終わる
                if (!listening) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                val now = System.currentTimeMillis()
                val events = if (intent.action == ACTION_WALK_START) detector.manualStart(now)
                else listOfNotNull(detector.manualStop(now))
                applyStepConfig()
                handleWalk(events)
                if (intent.action == ACTION_WALK_STOP) applyStepConfig()
                return START_STICKY
            }
            ACTION_RECONFIGURE -> {
                I18n.mode = Prefs.load(this).lang
                startForegroundCompat()
                stopListening()
                startListening()
                applyStepConfig()
                return START_STICKY
            }
            else -> {
                startForegroundCompat()
                Prefs.setTracking(this, true)
                startListening()
                applyStepConfig()
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        isRunning = false
        stopping = true
        stopSteps()
        stopListening()
        worker.shutdown()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------ 測位

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun startListening() {
        if (listening) return
        if (!hasLocationPermission()) {
            Log.w(TAG, "権限がないので記録を開始できない")
            lastText = tr("Location permission is missing", "位置情報の権限がありません")
            updateNotification()
            return
        }
        val s = Prefs.load(this)
        // 歩行中は速く・細かく。それ以外は今まで通りの設定値
        val minTime = if (fast) WalkRules.FAST_INTERVAL_MS else s.intervalSec * 1000L
        val minDist = if (fast) 0f else s.minMoveM.toFloat()

        val providers = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            lm.allProviders.contains(LocationManager.FUSED_PROVIDER)
        ) {
            providers += LocationManager.FUSED_PROVIDER
        } else {
            if (lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
                providers += LocationManager.GPS_PROVIDER
            }
            // 屋内や GPS が掴めない場所の保険。精度は劣るが穴が空きにくい
            if (!s.highAccuracy && lm.allProviders.contains(LocationManager.NETWORK_PROVIDER)) {
                providers += LocationManager.NETWORK_PROVIDER
            }
        }
        if (providers.isEmpty()) {
            lastText = tr("No location provider on this device", "この端末では位置情報を取得できません")
            updateNotification()
            return
        }

        try {
            for (p in providers) {
                if (fast && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    p == LocationManager.FUSED_PROVIDER
                ) {
                    // 既定の「バランス」品質だと Wi-Fi 程度の精度になり、歩いた距離が測れない
                    val req = LocationRequest.Builder(minTime)
                        .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                        .setMinUpdateDistanceMeters(0f)
                        .build()
                    lm.requestLocationUpdates(p, req, ContextCompat.getMainExecutor(this), this)
                } else {
                    lm.requestLocationUpdates(p, minTime, minDist, this, Looper.getMainLooper())
                }
            }
            listening = true
            Log.i(TAG, "記録開始 providers=$providers minTime=${minTime}ms minDist=${minDist}m fast=$fast")
        } catch (e: SecurityException) {
            Log.w(TAG, "requestLocationUpdates が拒否された", e)
            lastText = tr("Location permission is missing", "位置情報の権限がありません")
            updateNotification()
        }
    }

    private fun stopListening() {
        if (!listening) return
        try {
            lm.removeUpdates(this)
        } catch (e: SecurityException) {
            // 権限が取り消された直後。止める側なので無視してよい
        }
        listening = false
    }

    override fun onLocationChanged(location: Location) {
        // コールバックはメインスレッド。DB と通信はワーカーへ投げる
        val nowMs = System.currentTimeMillis()
        handleWalk(detector.tick(nowMs))
        if (detector.state == WalkState.WALKING) {
            val acc = if (location.hasAccuracy()) location.accuracy.toDouble() else null
            val tMs = location.time.takeIf { it > 0 } ?: nowMs
            walkDist.add(Fix(tMs = tMs, lat = location.latitude, lon = location.longitude, acc = acc))
            // アプリの地図用に詳しい軌跡を残す（精度の悪い測位は描かない）。サーバーへは送らない
            if (acc == null || acc <= WalkRules.MAX_ACCURACY_M) {
                val lat = location.latitude
                val lon = location.longitude
                worker.execute {
                    runCatching { walkRowId?.let { PointDb.get(this).walkTrackAdd(it, tMs / 1000, lat, lon, acc) } }
                }
            }
            saveWalkProgress(force = false)
        }

        // 保存・送信へ回すのは設定の間隔ごとに1回だけ。歩行の途中は「歩行中の送信間隔」まで広げる。
        // 普段の測位でも間引く: 測位を登録し直した直後（歩行の一時停止・終了で普段の測位に戻したとき）は
        // OS が最短間隔を待たずにすぐ1回届けるので、そのままだと余分な点が送られていた（1.5 まで）
        val s = Prefs.load(this)
        val interval = SaveThrottle.intervalSec(s.intervalSec, detector.state != WalkState.IDLE, s.walkUploadMin)
        val now = SystemClock.elapsedRealtime()
        if (!SaveThrottle.pass(lastPassedAt, now, interval)) return
        lastPassedAt = now
        worker.execute { ingest(location) }
    }

    @Deprecated("API 29 未満の互換のため")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit

    override fun onProviderEnabled(provider: String) = Unit

    override fun onProviderDisabled(provider: String) {
        Log.i(TAG, "provider が無効になった: $provider")
    }

    /**
     * 測位1件を取り込む。動いていなければ記録もしない（= 蓄積も送信も起きない）。
     * 比較の基準は「最後に記録した点」であって直前の測位ではない。
     */
    private fun ingest(location: Location) {
        val s = Prefs.load(this)
        val db = PointDb.get(this)

        val p = LatLon(location.latitude, location.longitude)
        val last = db.lastPoint()?.let { LatLon(it.lat, it.lon) }
        val (store, moved) = Geo.shouldStore(last, p, s.minMoveM)
        if (!store) {
            lastText = tr(
                "Still within ${moved?.toInt() ?: 0} m — not recorded",
                "移動 ${moved?.toInt() ?: 0} m 以内のため記録していません"
            )
            updateNotification()
            return
        }

        db.insert(
            t = location.time.takeIf { it > 0 }?.div(1000) ?: (System.currentTimeMillis() / 1000),
            lat = location.latitude,
            lon = location.longitude,
            acc = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
            alt = if (location.hasAltitude()) location.altitude else null,
            spd = if (location.hasSpeed()) location.speed.toDouble() else null,
        )
        storedCount++
        lastText = Geo.formatCoords(location.latitude, location.longitude)
        updateNotification()

        sendBroadcast(Intent(BROADCAST_POINT).setPackage(packageName))

        // モードに応じて送るか溜めるかは Uploader が決める
        try {
            Uploader.flush(this, manual = false)
        } catch (e: Exception) {
            Log.w(TAG, "送信に失敗", e)
        }
    }

    // ------------------------------------------------------------ 歩行

    /**
     * 設定と権限に合わせて歩数センサーを付けたり外したりする。
     * 自動検知がオフでも、手動の歩行中は歩数を数えるためにセンサーを使う。
     */
    private fun applyStepConfig() {
        val detect = Prefs.load(this).walkDetect
        detector.autoStart = detect
        if (!detect && !detector.manual) {
            stopSteps()
            notifyWalkChanged()
            return
        }
        val src = steps ?: StepSource(this) { t, n ->
            stepAcc.add(t, n)
            handleWalk(detector.onSteps(t, n))
        }
        steps = src
        sensorStatus = when (src.start()) {
            StepSource.Status.LISTENING -> null
            StepSource.Status.NO_PERMISSION -> "no-permission"
            StepSource.Status.NO_SENSOR -> "no-sensor"
            StepSource.Status.OFF -> "off"
        }
        if (sensorStatus == null) startMonitoring()
        walkStatus = statusName()
        notifyWalkChanged()
    }

    /** 歩数センサーが使えない理由（使えていれば null） */
    private var sensorStatus: String? = "off"

    /** 歩数センサーを外す。歩行中だったらその場で1回分として閉じる */
    private fun stopSteps() {
        steps?.stop()
        steps = null
        stopMonitoring()
        sensorStatus = "off"
        detector.finish()?.let { handleWalk(listOf(it)) }
        walkStatus = "off"
    }

    // ------------------------------------------------------------ 1分ごとの歩数

    /** センサーを聞き始めたら、計測区間を始めて1分おきに書き出す */
    private fun startMonitoring() {
        if (monitoring) return
        monitoring = true
        val now = System.currentTimeMillis() / 1000
        worker.execute { runCatching { monitorId = PointDb.get(this).monitorStart(now) } }
        main.removeCallbacks(stepTicker)
        main.postDelayed(stepTicker, 60_000L)
    }

    private fun stopMonitoring() {
        if (!monitoring) return
        flushSteps()
        monitoring = false
        main.removeCallbacks(stepTicker)
        worker.execute { monitorId = null }
    }

    /** たまった歩数を DB に足し込み、計測区間の終わりを今まで延ばす */
    private fun flushSteps() {
        val batch = stepAcc.drain()
        val now = System.currentTimeMillis() / 1000
        val prune = now - lastPruneAt > 3600
        if (prune) lastPruneAt = now
        worker.execute {
            runCatching {
                val db = PointDb.get(this)
                db.stepAdd(batch)
                monitorId?.let { db.monitorTouch(it, now) }
                if (prune) db.stepPrune(now)
            }
            // 書き終えてから知らせる（1.8 は書く前に知らせていて、画面が古い値を読んでいた）
            sendBroadcast(Intent(BROADCAST_STEPS).setPackage(packageName))
        }
    }

    // ------------------------------------------------------------ 音声案内

    /** 歩行の開始・終了を読み上げる（設定でオンのときだけ）。停止処理中は読まない */
    private fun say(text: String) {
        if (stopping || !Prefs.load(this).walkVoice) return
        val t = tts
        if (t != null && ttsReady) {
            speakNow(t, text)
            return
        }
        ttsQueue += text
        if (t == null) {
            tts = TextToSpeech(applicationContext) { status ->
                main.post {
                    val engine = tts ?: return@post
                    if (status == TextToSpeech.SUCCESS) {
                        ttsReady = true
                        ttsQueue.forEach { speakNow(engine, it) }
                    } else {
                        Log.w(TAG, "音声の準備に失敗 status=$status")
                    }
                    ttsQueue.clear()
                }
            }
        }
    }

    private fun speakNow(t: TextToSpeech, text: String) {
        t.language = I18n.locale
        // 音楽を聞いていても、案内として一時的に音量を下げて割り込む
        t.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        t.speak(text, TextToSpeech.QUEUE_ADD, null, "walk-${System.currentTimeMillis()}")
    }

    /** 終わったときの読み上げ「歩行を終了しました。1.2キロメートル、15分でした。」 */
    private fun endSpeech(meters: Double, durationMs: Long, kept: Boolean): String {
        val base = tr("Walk ended.", "歩行を終了しました。")
        if (!kept) return base
        val min = (durationMs / 60_000.0).let { if (it < 1) 1 else Math.round(it).toInt() }
        val dist = if (I18n.ja) {
            if (meters < 1000) "${meters.toInt()}メートル" else String.format(java.util.Locale.US, "%.1fキロメートル", meters / 1000)
        } else {
            if (meters < 1000) "${meters.toInt()} meters" else String.format(java.util.Locale.US, "%.1f kilometers", meters / 1000)
        }
        return base + " " + tr("$dist in $min minutes.", "${dist}、${min}分でした。")
    }

    private fun statusName(): String = when {
        detector.manual -> "manual"
        detector.state == WalkState.WALKING -> "walking"
        detector.state == WalkState.PAUSED -> "paused"
        sensorStatus != null -> sensorStatus!!
        else -> "idle"
    }

    /** 歩行の出来事を受けて、測位の速さ・DB・通知を合わせる（メインスレッド） */
    private fun handleWalk(events: List<WalkEvent>) {
        if (events.isEmpty()) {
            if (detector.state != WalkState.IDLE) saveWalkProgress(force = false)
            return
        }
        for (e in events) {
            when (e) {
                is WalkEvent.Started -> {
                    walkDist.reset()
                    val startT = e.startMs / 1000
                    val st = detector.steps
                    val manual = detector.manual
                    worker.execute {
                        runCatching {
                            val db = PointDb.get(this)
                            val id = db.walkInsert(startT, startT, st, 0.0, 0, manual)
                            walkRowId = id
                            db.walkSample(id, startT, 0.0, 0)
                        }
                    }
                    lastWalkSaveAt = SystemClock.elapsedRealtime()
                    say(tr("Walk started.", "歩行を開始しました。"))
                    setFast(true)
                    main.removeCallbacks(walkTicker)
                    main.postDelayed(walkTicker, WALK_TICK_MS)
                }
                WalkEvent.Resumed -> {
                    // 立ち止まっていたあいだの移動（乗り物など）は距離に足さない
                    walkDist.breakTrail()
                    setFast(true)
                    saveWalkProgress(force = true)
                }
                WalkEvent.Paused -> {
                    saveWalkProgress(force = true)
                    setFast(false)
                }
                is WalkEvent.Ended -> {
                    val startT = e.startMs / 1000
                    val endT = e.endMs / 1000
                    val st = e.steps
                    val dist = walkDist.meters
                    val fixes = walkDist.fixes
                    val manual = e.manual
                    // 自動の歩行は、速度・歩幅・ピッチが歩き・走りらしくなければ残さない
                    val reason = if (manual) null else WalkQuality.check(
                        dist, fixes, st, e.activeMs, Prefs.load(this).walkCriteria, e.durationMs
                    )
                    val keep = e.worthKeeping && reason == null
                    if (reason != null) Log.i(TAG, "歩行を除外 reason=$reason")
                    worker.execute {
                        runCatching {
                            val db = PointDb.get(this)
                            walkRowId?.let { id ->
                                if (keep) {
                                    db.walkSample(id, endT, dist, st)
                                    db.walkUpdate(id, startT, endT, st, dist, fixes, done = true, manual = manual)
                                } else {
                                    db.walkDelete(id)
                                }
                            }
                            walkRowId = null
                        }
                    }
                    Log.i(TAG, "歩行終了 keep=$keep manual=$manual steps=$st dist=${dist.toInt()}m")
                    say(endSpeech(WalkFormat.distance(dist, fixes, st).first, e.durationMs, keep))
                    walkDist.reset()
                    setFast(false)
                    main.removeCallbacks(walkTicker)
                }
            }
        }
        if (steps != null || detector.state != WalkState.IDLE) walkStatus = statusName()
        updateNotification()
        notifyWalkChanged()
    }

    /** 歩行中の途中経過を DB に書き、推移グラフ用のサンプルを1つ残す。頻繁すぎないよう間引く */
    private fun saveWalkProgress(force: Boolean) {
        if (detector.state == WalkState.IDLE) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastWalkSaveAt < WALK_SAVE_EVERY_MS) return
        lastWalkSaveAt = now
        val startT = detector.startMs / 1000
        val endT = detector.currentEndMs(System.currentTimeMillis()) / 1000
        val nowT = System.currentTimeMillis() / 1000
        val st = detector.steps
        val dist = walkDist.meters
        val fixes = walkDist.fixes
        val manual = detector.manual
        worker.execute {
            runCatching {
                walkRowId?.let { id ->
                    val db = PointDb.get(this)
                    db.walkSample(id, nowT, dist, st)
                    db.walkUpdate(id, startT, endT, st, dist, fixes, done = false, manual = manual)
                }
            }
        }
        updateNotification()
        notifyWalkChanged()
    }

    /** 測位の速さを切り替える。変わるときだけ登録し直す */
    private fun setFast(on: Boolean) {
        if (fast == on) return
        fast = on
        if (listening && !stopping) {
            stopListening()
            startListening()
        }
    }

    private fun notifyWalkChanged() {
        sendBroadcast(Intent(BROADCAST_WALK).setPackage(packageName))
    }

    // ------------------------------------------------------------ 通知

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL_ID,
            tr("Recording", "記録中"),
            // 記録中ずっと出る通知なので、音も出さず一覧でも静かにしておく
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = tr(
                "Shown while GeoLogger is recording your location",
                "GeoLogger が位置を記録しているあいだ表示されます"
            )
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, LocationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val walkLine = Geo.formatDistance(walkDist.meters) + " · " +
            WalkFormat.duration(detector.currentEndMs(System.currentTimeMillis()) - detector.startMs)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_logging)
            .setContentTitle(
                when (detector.state) {
                    WalkState.WALKING -> tr("Walking", "歩行中") + " · " + walkLine
                    WalkState.PAUSED -> tr("GeoLogger is recording · walk paused", "GeoLogger 記録中 · 歩行は一時停止")
                    WalkState.IDLE -> tr("GeoLogger is recording", "GeoLogger 記録中")
                }
            )
            .setContentText(lastText)
            .setSubText(
                if (storedCount > 0) tr("$storedCount points this session", "今回 $storedCount 点") else null
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, tr("Stop", "停止"), stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun startForegroundCompat() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIFY_ID, n)
        }
    }

    private fun updateNotification() {
        if (stopping) return
        getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, buildNotification())
    }
}
