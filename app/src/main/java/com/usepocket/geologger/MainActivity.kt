package com.usepocket.geologger

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.usepocket.geologger.data.Point
import com.usepocket.geologger.data.PointDb
import com.usepocket.geologger.data.Prefs
import com.usepocket.geologger.data.Settings
import com.usepocket.geologger.data.Stats
import com.usepocket.geologger.data.Walk
import com.usepocket.geologger.export.ExportRange
import com.usepocket.geologger.export.Exporter
import com.usepocket.geologger.export.Formats
import com.usepocket.geologger.geo.Geo
import com.usepocket.geologger.geo.LatLon
import com.usepocket.geologger.net.UploadStatus
import com.usepocket.geologger.net.Uploader
import com.usepocket.geologger.service.LocationService
import com.usepocket.geologger.ui.ExportScreen
import com.usepocket.geologger.ui.GeoLoggerTheme
import com.usepocket.geologger.ui.Hue
import com.usepocket.geologger.ui.LogScreen
import com.usepocket.geologger.ui.MapScreen
import com.usepocket.geologger.ui.SettingsScreen
import com.usepocket.geologger.ui.WalksScreen
import com.usepocket.geologger.ui.WalkDetailScreen
import com.usepocket.geologger.ui.WalkCompareScreen
import com.usepocket.geologger.i18n.I18n
import com.usepocket.geologger.i18n.tr
import com.usepocket.geologger.walk.WalkSample
import com.usepocket.geologger.walk.WalkQuality
import androidx.activity.compose.BackHandler
import com.usepocket.geologger.walk.StepSource
import com.usepocket.geologger.walk.WalkDays
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LIST_LIMIT = 300
private const val MAX_DRAW = 1200
/** 歩行一覧に出す日数 */
private const val WALK_DAYS = 30

class MainActivity : ComponentActivity() {

    private var onPointRecorded: (() -> Unit)? = null
    /** 歩数だけ読み直す（画面全体を読み直すより軽い） */
    private var onStepsSaved: (() -> Unit)? = null

    private val pointReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == LocationService.BROADCAST_STEPS) onStepsSaved?.invoke()
            else onPointRecorded?.invoke()
        }
    }

    /** 画面に出すバージョン（debug ビルドは 1.2-debug のように出る） */
    private val versionLabel: String by lazy {
        runCatching {
            @Suppress("DEPRECATION")
            val info = packageManager.getPackageInfo(packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
            "${info.versionName} ($code)"
        }.getOrDefault("?")
    }

    /** 歩数センサー用の「身体活動」の権限。許可されたらサービスに組み込み直させる */
    private val requestActivity = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) LocationService.reconfigure(this)
        else toast(tr(
            "Without “Physical activity” access, walks are not detected. Location recording is unaffected.",
            "「身体活動」を許可しないと歩行を検知できません。位置の記録には影響しません。"
        ))
        onPointRecorded?.invoke()
    }

    // 前景位置の許可 → 続けて背景位置を求める、という二段構え。
    // Android はこの順でなければ背景位置を要求できない。
    private val requestForeground = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (!granted) {
            toast(tr("Location permission was denied.", "位置情報の権限が許可されませんでした。"))
            return@registerForActivityResult
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingBackgroundPrompt = true
        } else {
            beginTracking()
        }
    }

    private val requestBackground = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            toast(tr(
                "Recording will stop when the screen goes off. Choose “Allow all the time” to log in the background.",
                "このままでは画面が消えると記録が止まります。裏で記録するには「常に許可」を選んでください。"
            ))
        }
        beginTracking()
    }

    private val requestNotifications = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // 拒否されても記録自体は続く。通知が出ないだけ。続けて歩数の権限を尋ねる
        askActivityOnce()
    }

    private var pendingBackgroundPrompt by mutableStateOf(false)
    private var startAfterPermission: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        I18n.mode = Prefs.load(this).lang

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            // 通知の許可と重ねて出すと片方が消えるので、どちらか一方だけ尋ねる
            askActivityOnce()
        }

        // 設定では記録中なのにサービスが居なければ立て直す。
        // 端末の再起動では BootReceiver が拾うが、そこで権限が足りなかった場合や、
        // メーカー独自の省電力機能に殺された場合の取りこぼしをここで拾う。
        // アプリが前面にある状態なので、前景サービスを開始してよい。
        if (Prefs.isTracking(this) && !LocationService.isRunning) {
            LocationService.start(this)
        }

        // 起動時に、溜まっていれば送信を試みる
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { Uploader.flush(this@MainActivity, manual = false) }
        }

        setContent {
            GeoLoggerTheme {
                AppRoot()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            pointReceiver,
            IntentFilter(LocationService.BROADCAST_POINT).apply {
                addAction(LocationService.BROADCAST_WALK)
                addAction(LocationService.BROADCAST_STEPS)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        // 裏から戻ったとき、離れていたあいだの変化を読み直す（1.8 までは読み直していなかった）
        onPointRecorded?.invoke()
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(pointReceiver) }
    }

    // ---------------------------------------------------------- 画面本体

    @Composable
    private fun AppRoot() {
        var tab by remember { mutableStateOf("log") }
        var reload by remember { mutableStateOf(0) }

        var stats by remember { mutableStateOf(Stats(0, 0, 0, null, null)) }
        var status by remember { mutableStateOf(UploadStatus(null, "", 0, false)) }
        var points by remember { mutableStateOf(emptyList<Point>()) }
        var settings by remember { mutableStateOf(Prefs.load(this)) }
        var tracking by remember { mutableStateOf(Prefs.isTracking(this)) }
        // 「設定では記録中」と「実際に動いている」を分けて持つ。
        // 食い違っていたら画面で知らせる（黙って止まっているのがいちばん困る）
        var serviceAlive by remember { mutableStateOf(LocationService.isRunning) }
        var busy by remember { mutableStateOf<String?>(null) }

        // 歩行
        var walks by remember { mutableStateOf(emptyList<Walk>()) }
        var walkStatus by remember { mutableStateOf(LocationService.walkStatus) }
        // 1.3 までに残った、基準に合わない自動の歩行
        var unfitIds by remember { mutableStateOf(emptyList<Long>()) }
        // 推移を比べられる歩行（新しい順）と、比べる画面を開いているか
        var compareCands by remember { mutableStateOf(emptyList<Walk>()) }
        // 直近3時間の1分ごとの歩数（1.8〜）
        var stepBins by remember { mutableStateOf(emptyList<com.usepocket.geologger.walk.StepBin>()) }
        var stepsTick by remember { mutableStateOf(0) }
        var comparing by remember { mutableStateOf(false) }
        // 詳細を開いている歩行
        var walkDetail by remember { mutableStateOf<Long?>(null) }
        var detailWalk by remember { mutableStateOf<Walk?>(null) }
        var detailSamples by remember { mutableStateOf(emptyList<WalkSample>()) }
        var detailTrack by remember { mutableStateOf(emptyList<Point>()) }
        var detailTrackDetailed by remember { mutableStateOf(true) }

        // 地図
        var mapRange by remember { mutableStateOf("today") }
        var mapPoints by remember { mutableStateOf(emptyList<Point>()) }
        var mapTruncated by remember { mutableStateOf(false) }
        var pick by remember { mutableStateOf(-1) }

        // エクスポート
        var formatKey by remember { mutableStateOf("csv") }
        var range by remember { mutableStateOf(ExportRange.ALL) }
        var counts by remember { mutableStateOf(emptyMap<ExportRange, Int>()) }
        var exporting by remember { mutableStateOf(false) }
        var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        var lastExport by remember { mutableStateOf<String?>(null) }

        var confirm by remember { mutableStateOf<Triple<String, String, () -> Unit>?>(null) }

        val db = PointDb.get(this)

        suspend fun refresh() = withContext(Dispatchers.IO) {
            val st = db.stats()
            val us = Uploader.status(this@MainActivity)
            val pts = db.recent(LIST_LIMIT)
            val cnt = ExportRange.entries.associateWith { Exporter.count(this@MainActivity, it) }
            val now = System.currentTimeMillis() / 1000
            val ws = db.walksSince(WalkDays.dayStart(now) - (WALK_DAYS - 1) * 86400L)
            val bins = loadStepBins()
            val sampled = db.walkIdsWithSamples()
            val cands = ws.filter { it.done && it.fixes >= 3 && it.id in sampled }.take(20)
            val unfit = db.walksAutoDone().filter { WalkQuality.check(it, Prefs.load(this@MainActivity).walkCriteria) != null }.map { it.id }
            withContext(Dispatchers.Main) {
                stats = st; status = us; points = pts; counts = cnt
                walks = ws
                unfitIds = unfit
                compareCands = cands
                stepBins = bins
                walkStatus = if (LocationService.isRunning) LocationService.walkStatus else "off"
                settings = Prefs.load(this@MainActivity)
                tracking = Prefs.isTracking(this@MainActivity)
                serviceAlive = LocationService.isRunning
            }
        }

        suspend fun refreshMap() = withContext(Dispatchers.IO) {
            val since = when (mapRange) {
                "today" -> {
                    val c = java.util.Calendar.getInstance().apply {
                        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
                        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
                    }
                    c.timeInMillis / 1000
                }
                "week" -> System.currentTimeMillis() / 1000 - 7 * 86400
                else -> null
            }
            // 新しい順に取ってから古い順へ戻す（上限超過時は新しいほうを残す）
            val got = db.recent(MAX_DRAW, since)
            withContext(Dispatchers.Main) {
                mapTruncated = got.size >= MAX_DRAW
                mapPoints = got.asReversed()
                pick = -1
            }
        }

        LaunchedEffect(reload) { refresh() }
        // 歩数のグラフだけ読み直す: サービスが1分ごとに書き終えたとき（stepsTick）と、
        // 歩行タブを開いているあいだは1分おき（記録を止めていても、3時間の範囲が進むように）
        LaunchedEffect(stepsTick, tab) {
            if (tab == "walks") stepBins = withContext(Dispatchers.IO) { loadStepBins() }
        }
        LaunchedEffect(tab) {
            while (tab == "walks") {
                kotlinx.coroutines.delay(60_000)
                stepsTick++
            }
        }
        LaunchedEffect(reload, mapRange) { refreshMap() }
        // 歩行の詳細（歩行中なら、届くたびに途中経過を読み直す）
        LaunchedEffect(reload, walkDetail) {
            val id = walkDetail
            if (id == null) {
                detailWalk = null; detailSamples = emptyList()
            } else {
                val (w, smp) = withContext(Dispatchers.IO) { db.walkGet(id) to db.walkSamples(id) }
                if (w == null) walkDetail = null
                // 詳しい軌跡（1.6〜）。無ければ、その時間に保存した点で代わりに描く
                val (trk, detailed) = withContext(Dispatchers.IO) {
                    val t = db.walkTrack(id)
                    if (t.isNotEmpty() || w == null) t to true else db.pointsBetween(w.startT, w.endT) to false
                }
                detailWalk = w; detailSamples = smp; detailTrack = trk; detailTrackDetailed = detailed
            }
        }

        // サービスが点を記録したら表示を更新する
        LaunchedEffect(Unit) {
            onPointRecorded = { reload++ }
            onStepsSaved = { stepsTick++ }
        }

        startAfterPermission = { reload++ }

        if (pendingBackgroundPrompt) {
            AlertDialog(
                onDismissRequest = { pendingBackgroundPrompt = false },
                containerColor = Hue.card,
                title = { Text(tr("Allow location all the time", "位置情報を「常に許可」に"), color = Hue.text) },
                text = {
                    Text(
                        tr(
                            "Android asks for background access separately. On the next screen choose " +
                                "“Allow all the time”, otherwise recording stops when the screen goes off.",
                            "裏での位置情報は別に許可が必要です。次の画面で「常に許可」を選んでください。" +
                                "選ばないと、画面が消えたときに記録が止まります。"
                        ),
                        color = Hue.dim, fontSize = 13.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        pendingBackgroundPrompt = false
                        requestBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    }) { Text(tr("Continue", "続ける"), color = Hue.pick) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        pendingBackgroundPrompt = false
                        beginTracking()
                        reload++
                    }) { Text(tr("Skip", "あとで"), color = Hue.faint) }
                }
            )
        }

        confirm?.let { (title, body, action) ->
            AlertDialog(
                onDismissRequest = { confirm = null },
                containerColor = Hue.card,
                title = { Text(title, color = Hue.text) },
                text = { Text(body, color = Hue.dim, fontSize = 13.sp) },
                confirmButton = {
                    TextButton(onClick = { confirm = null; action() }) {
                        Text(tr("OK", "実行"), color = Hue.bad)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirm = null }) { Text(tr("Cancel", "キャンセル"), color = Hue.faint) }
                }
            )
        }

        Scaffold(
            containerColor = Hue.bg,
            bottomBar = {
                Column {
                    HorizontalDivider(color = Color(0xFF22262B))
                    Row(Modifier.fillMaxWidth().background(Color(0xFF121417))) {
                        listOf(
                            "log" to tr("Log", "記録"), "walks" to tr("Walks", "歩行"), "map" to tr("Map", "地図"),
                            "export" to tr("Export", "書き出し"), "settings" to tr("Settings", "設定")
                        ).forEach { (key, label) ->
                            val on = tab == key
                            Column(
                                Modifier.weight(1f).clickable { tab = key; walkDetail = null; comparing = false }.padding(vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    Modifier.width(20.dp).height(3.dp).background(
                                        if (on) Hue.accent else Color.Transparent,
                                        RoundedCornerShape(2.dp)
                                    )
                                )
                                Text(
                                    label,
                                    color = if (on) Hue.pillOnText else Hue.faint,
                                    fontSize = 12.sp,
                                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        ) { inner ->
            Column(Modifier.fillMaxSize().padding(inner)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Text(
                        "GeoLogger",
                        color = Hue.text, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "v$versionLabel",
                        color = Hue.faint, fontSize = 12.sp,
                        modifier = Modifier.padding(start = 8.dp, bottom = 3.dp)
                    )
                }
                when (tab) {
                    "log" -> LogScreen(
                        stats = stats, status = status, points = points,
                        tracking = tracking, serviceAlive = serviceAlive,
                        settings = settings, busy = busy,
                        onToggleTracking = {
                            lifecycleScope.launch {
                                busy = "track"
                                if (tracking) {
                                    LocationService.stop(this@MainActivity)
                                    Prefs.setTracking(this@MainActivity, false)
                                } else {
                                    askPermissionsThenStart()
                                }
                                busy = null
                                reload++
                            }
                        },
                        onCaptureOnce = {
                            lifecycleScope.launch {
                                busy = "capture"
                                captureOnce()
                                busy = null
                                reload++
                            }
                        },
                        onUploadNow = {
                            lifecycleScope.launch {
                                busy = "flush"
                                val r = withContext(Dispatchers.IO) {
                                    Uploader.flush(this@MainActivity, manual = true)
                                }
                                busy = null
                                reload++
                                when {
                                    r.skipped == "no credentials" ->
                                        toast(tr("Enter the server ID and password in Settings first.", "先に設定でサーバーの ID とパスワードを入れてください。"))
                                    r.error != null -> toast(tr("Upload failed: ${r.error}", "送信に失敗しました: ${r.error}"))
                                    r.sentCount == 0 -> toast(tr("Every point has already been sent.", "すべて送信済みです。"))
                                    else -> toast(tr("Uploaded ${r.sentCount} point(s).", "${r.sentCount} 点を送信しました。"))
                                }
                            }
                        }
                    )

                    "walks" -> {
                        val openId = walkDetail
                        val w = detailWalk
                        if (comparing) {
                            BackHandler { comparing = false }
                            WalkCompareScreen(
                                candidates = compareCands,
                                loadSamples = { ids ->
                                    withContext(Dispatchers.IO) { ids.associateWith { db.walkSamples(it) } }
                                },
                                onBack = { comparing = false },
                            )
                        } else if (openId != null && w != null && w.id == openId) {
                            BackHandler { walkDetail = null }
                            val sameDay = walks.filter { WalkDays.dayStart(it.startT) == WalkDays.dayStart(w.startT) }
                                .sortedBy { it.startT }
                            WalkDetailScreen(
                                walk = w,
                                number = (sameDay.indexOfFirst { it.id == w.id } + 1).coerceAtLeast(1),
                                samples = detailSamples,
                                track = detailTrack,
                                detailedTrack = detailTrackDetailed,
                                onBack = { walkDetail = null },
                                onDelete = {
                                    lifecycleScope.launch {
                                        withContext(Dispatchers.IO) { db.walkDelete(w.id) }
                                        walkDetail = null
                                        toast(tr("Walk deleted.", "歩行を削除しました。"))
                                        reload++
                                    }
                                },
                                onEnd = {
                                    LocationService.walkStop(this@MainActivity)
                                    reload++
                                }
                            )
                        } else {
                            WalksScreen(
                                walks = walks,
                                walkStatus = walkStatus,
                                tracking = tracking && serviceAlive,
                                walkDetect = settings.walkDetect,
                                days = WALK_DAYS,
                                onAllow = { askActivity() },
                                onStartRecording = {
                                    askPermissionsThenStart()
                                    reload++
                                },
                                onWalkStart = {
                                    LocationService.walkStart(this@MainActivity)
                                    reload++
                                },
                                onWalkStop = {
                                    LocationService.walkStop(this@MainActivity)
                                    reload++
                                },
                                onOpen = { walkDetail = it },
                                unfitCount = unfitIds.size,
                                criteria = settings.walkCriteria,
                                canCompare = compareCands.isNotEmpty(),
                                stepBins = stepBins,
                                onCompare = { comparing = true },
                                onRemoveUnfit = {
                                    val ids = unfitIds
                                    lifecycleScope.launch {
                                        withContext(Dispatchers.IO) { db.walkDeleteAll(ids) }
                                        toast(tr("${ids.size} walks deleted.", "${ids.size} 件の歩行を削除しました。"))
                                        reload++
                                    }
                                },
                            )
                        }
                    }

                    "map" -> MapScreen(
                        points = mapPoints, rangeKey = mapRange, truncated = mapTruncated,
                        maxDraw = MAX_DRAW, selected = pick,
                        onRange = { mapRange = it }, onSelect = { pick = it }
                    )

                    "export" -> ExportScreen(
                        formatKey = formatKey, range = range, counts = counts,
                        busy = exporting, progress = progress, lastResult = lastExport,
                        onFormat = { formatKey = it },
                        onRange = { range = it },
                        onShare = {
                            lifecycleScope.launch {
                                exporting = true; progress = null; lastExport = null
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        Exporter.write(this@MainActivity, formatKey, range) { w, t ->
                                            progress = w to t
                                        }
                                    }
                                }
                                exporting = false; progress = null
                                res.onSuccess { r ->
                                    if (!r.ok || r.file == null) {
                                        toast(r.message ?: tr("Nothing to export", "書き出す点がありません"))
                                    } else {
                                        lastExport = "${r.file.name}\n" + tr("%,d points", "%,d 点").format(r.count) + "  ·  %,d KB".format(r.bytes / 1024)
                                        startActivity(
                                            Intent.createChooser(
                                                Exporter.shareIntent(this@MainActivity, r.file, Formats.byKey(formatKey).mime),
                                                tr("Export ${r.count} points", "${r.count} 点を書き出し")
                                            )
                                        )
                                    }
                                }.onFailure { toast(tr("Export failed: ${it.message}", "書き出しに失敗しました: ${it.message}")) }
                            }
                        },
                        onSaveToDownloads = {
                            lifecycleScope.launch {
                                exporting = true; progress = null; lastExport = null
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val r = Exporter.write(this@MainActivity, formatKey, range) { w, t ->
                                            progress = w to t
                                        }
                                        if (r.ok && r.file != null) {
                                            val where = Exporter.saveToDownloads(
                                                this@MainActivity, r.file, Formats.byKey(formatKey).mime
                                            )
                                            r to where
                                        } else r to null
                                    }
                                }
                                exporting = false; progress = null
                                res.onSuccess { (r, where) ->
                                    if (where == null) toast(r.message ?: tr("Nothing to export", "書き出す点がありません"))
                                    else {
                                        lastExport = "$where\n" + tr("%,d points", "%,d 点").format(r.count) + "  ·  %,d KB".format(r.bytes / 1024)
                                        toast(tr("Saved to $where", "$where に保存しました"))
                                    }
                                }.onFailure { toast(tr("Save failed: ${it.message}", "保存に失敗しました: ${it.message}")) }
                            }
                        }
                    )

                    "settings" -> SettingsScreen(
                        s = settings,
                        version = versionLabel,
                        onChange = { next, restart, retry ->
                            val prev = settings
                            settings = next
                            // 歩行検知を入れたときに権限がまだなら、その場で尋ねる
                            if (next.walkDetect && !prev.walkDetect) askActivity()
                            // 表示言語はその場で切り替える（通知の文言はサービスに読み直させる）
                            val langChanged = next.lang != prev.lang
                            if (langChanged) I18n.mode = next.lang
                            lifecycleScope.launch(Dispatchers.IO) {
                                Prefs.save(this@MainActivity, next)
                                if (restart || langChanged) LocationService.reconfigure(this@MainActivity)
                                if (retry) {
                                    Uploader.unblock()
                                    runCatching { Uploader.flush(this@MainActivity, manual = true) }
                                }
                                withContext(Dispatchers.Main) { reload++ }
                            }
                        },
                        onOpenSite = { openUrl(settings.serverUrl) },
                        onOpenAppSettings = {
                            startActivity(
                                Intent(
                                    AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", packageName, null)
                                )
                            )
                        },
                        onBatterySettings = { openBatterySettings() },
                        onPrune = {
                            confirm = Triple(
                                tr("Tidy up storage", "保存データの整理"),
                                tr(
                                    "Delete points older than 30 days that have already been uploaded. " +
                                        "Anything still queued is kept.",
                                    "送信済みで30日より古い点を削除します。まだ送っていない点は残します。"
                                )
                            ) {
                                lifecycleScope.launch {
                                    val n = withContext(Dispatchers.IO) { db.deleteSentOlderThan(30) }
                                    toast(tr("%,d uploaded points removed.".format(n), "送信済みの点を %,d 件削除しました。".format(n)))
                                    reload++
                                }
                            }
                        },
                        onDeleteAll = {
                            confirm = Triple(
                                tr("Delete every point?", "すべての点を削除しますか？"),
                                tr(
                                    "This erases all stored locations on this phone, including any that " +
                                        "have not been uploaded. Points already accepted by the server stay there. " +
                                        "Walk records are kept.",
                                    "この端末に保存した位置をすべて消します（まだ送っていない点も含みます）。" +
                                        "サーバーが受け取った点はサーバーに残ります。歩行の記録は消えません。"
                                )
                            ) {
                                lifecycleScope.launch {
                                    val n = withContext(Dispatchers.IO) { db.deleteAll() }
                                    toast(tr("%,d points removed.".format(n), "%,d 件の点を削除しました。".format(n)))
                                    reload++
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------ 動作

    private fun askPermissionsThenStart() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) {
            requestForeground.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingBackgroundPrompt = true
            return
        }
        beginTracking()
    }

    /**
     * 直近3時間の1分ごとの歩数。いま聞いている途中の計測区間は、書き出しの遅れ（最大1分）を今まで延ばして見せる。
     * IO スレッドで呼ぶ。
     */
    private fun loadStepBins(): List<com.usepocket.geologger.walk.StepBin> {
        val db = PointDb.get(this)
        val now = System.currentTimeMillis() / 1000
        val from = now - 3 * 3600
        val listening = LocationService.isRunning &&
            LocationService.walkStatus !in setOf("off", "no-permission", "no-sensor")
        val spans = db.monitorSpansSince(from).toMutableList()
        if (listening && spans.isNotEmpty()) spans[spans.lastIndex] = spans.last().first to now
        return com.usepocket.geologger.walk.StepBins.build(db.stepMinutesSince(from - 60), spans, from, now, 60)
    }

    /** 「身体活動」の権限を求める。Android 9 以下は権限なしで歩数センサーが読める */
    private fun askActivity() {
        if (StepSource.hasPermission(this)) {
            LocationService.reconfigure(this)
            return
        }
        Prefs.setFlag(this, "askedActivity")
        requestActivity.launch(Manifest.permission.ACTIVITY_RECOGNITION)
    }

    /** 1.2 へ更新した人に一度だけ自動で尋ねる。断られたら以後は Walks タブのボタンから */
    private fun askActivityOnce() {
        if (!Prefs.load(this).walkDetect || StepSource.hasPermission(this)) return
        if (Prefs.flag(this, "askedActivity")) return
        askActivity()
    }

    private fun beginTracking() {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER) &&
            !lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        ) {
            toast(tr("Turn on location in Android settings first.", "先に Android の設定で位置情報をオンにしてください。"))
            startActivity(Intent(AndroidSettings.ACTION_LOCATION_SOURCE_SETTINGS))
            return
        }
        LocationService.start(this)
        startAfterPermission?.invoke()
    }

    /** 「いま測る」。記録していない状態でも1点だけ取り込む。 */
    @SuppressLint("MissingPermission")
    private suspend fun captureOnce() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) {
            requestForeground.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            return
        }
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        // 直近の測位があればそれを使う。無ければ GPS を1回だけ回す
        val last = sequenceOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { lm.allProviders.contains(it) }
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }

        if (last == null) {
            toast(tr("No fix available yet. Start recording and give it a moment.", "まだ位置が取れていません。記録を開始して少し待ってください。"))
            return
        }
        val s = Prefs.load(this)
        withContext(Dispatchers.IO) {
            val db = PointDb.get(this@MainActivity)
            val lastStored = db.lastPoint()?.let { LatLon(it.lat, it.lon) }
            val (store, moved) = Geo.shouldStore(lastStored, LatLon(last.latitude, last.longitude), s.minMoveM)
            if (!store) {
                withContext(Dispatchers.Main) {
                    toast(
                        tr(
                            "Still within ${moved?.toInt() ?: 0} m of the last point, so nothing was stored. " +
                                "The minimum movement can be changed in Settings.",
                            "前の点から ${moved?.toInt() ?: 0} m 以内なので記録しませんでした。" +
                                "記録する移動距離は設定で変えられます。"
                        )
                    )
                }
                return@withContext
            }
            db.insert(
                t = last.time.takeIf { it > 0 }?.div(1000) ?: (System.currentTimeMillis() / 1000),
                lat = last.latitude,
                lon = last.longitude,
                acc = if (last.hasAccuracy()) last.accuracy.toDouble() else null,
                alt = if (last.hasAltitude()) last.altitude else null,
                spd = if (last.hasSpeed()) last.speed.toDouble() else null,
            )
            runCatching { Uploader.flush(this@MainActivity, manual = false) }
        }
    }

    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { toast(tr("Could not open $url", "$url を開けませんでした")) }
    }

    @SuppressLint("BatteryLife")
    private fun openBatterySettings() {
        runCatching {
            startActivity(
                Intent(
                    AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        }.onFailure {
            runCatching { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure { toast(tr("Could not open the battery settings.", "電池の設定を開けませんでした。")) }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
