package com.usepocket.geologger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.usepocket.geologger.data.Point
import com.usepocket.geologger.data.Settings
import com.usepocket.geologger.data.Stats
import com.usepocket.geologger.export.ExportRange
import com.usepocket.geologger.export.Formats
import com.usepocket.geologger.geo.Geo
import com.usepocket.geologger.geo.LatLon
import com.usepocket.geologger.net.Protocol
import com.usepocket.geologger.net.UploadStatus
import com.usepocket.geologger.i18n.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun time(sec: Long?): String =
    if (sec == null || sec <= 0) "--"
    else SimpleDateFormat("MM/dd HH:mm", Locale.US).format(Date(sec * 1000))

// ------------------------------------------------------------------ Log

@Composable
fun LogScreen(
    stats: Stats,
    status: UploadStatus,
    points: List<Point>,
    tracking: Boolean,
    /** 設定上の「記録中」ではなく、サービスが実際に動いているか */
    serviceAlive: Boolean,
    settings: Settings,
    busy: String?,
    onToggleTracking: () -> Unit,
    onCaptureOnce: () -> Unit,
    onUploadNow: () -> Unit,
) {
    val walked = Geo.totalDistance(points.asReversed().map { LatLon(it.lat, it.lon) })

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp)) {
        item {
            // 「記録中のはずなのに動いていない」を黙って見逃さない
            val stalled = tracking && !serviceAlive
            Card(
                fill = if (stalled) Hue.badBg else if (tracking) Hue.goodBg else Hue.card,
                edge = if (stalled) Hue.badEdge else if (tracking) Hue.goodEdge else Hue.cardEdge
            ) {
                Text(
                    if (stalled) tr("Recording stopped", "記録が止まっています") else if (tracking) tr("Recording", "記録中") else tr("Not recording", "記録していません"),
                    color = Hue.text, fontSize = 17.sp, fontWeight = FontWeight.Bold
                )
                Note(
                    if (stalled)
                        tr(
                            "The recorder is switched on but is not running. Android most likely stopped " +
                                "it. Tap Stop and then Start recording again, and exclude the app from " +
                                "battery optimisation in Settings.",
                            "記録はオンなのに動いていません。Android に止められた可能性が高いです。" +
                                "「停止」を押してからもう一度「記録を開始」し、設定から電池の最適化の対象外にしてください。"
                        )
                    else if (tracking)
                        tr(
                            "A fix is taken at most every ${settings.intervalSec} s, and stored only " +
                                "when you have moved ${settings.minMoveM} m or more. Recording resumes " +
                                "by itself after the phone restarts." +
                                if (settings.walkDetect) " While you walk, fixes speed up to measure the " +
                                    "walk (see Walks), and a point is sent to the server " +
                                    (if (settings.walkUploadMin > 0) "at most every ${settings.walkUploadMin} min." else "at the normal interval.") else "",
                            "測位は最短 ${settings.intervalSec} 秒ごとで、${settings.minMoveM} m 以上動いたときだけ" +
                                "記録します。端末を再起動しても自動で再開します。" +
                                if (settings.walkDetect) "歩いているあいだは歩行を測るため測位が速くなり（「歩行」タブ）、" +
                                    "サーバーへ送る点は" +
                                    (if (settings.walkUploadMin > 0) "最短 ${settings.walkUploadMin} 分ごとになります。" else "普段と同じ間隔です。") else ""
                        )
                    else
                        tr("Start recording to log your location in the background.", "「記録を開始」で、裏で位置を記録します。")
                )
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton(
                        label = if (busy == "track") "…" else if (tracking) tr("Stop", "停止") else tr("Start recording", "記録を開始"),
                        modifier = Modifier.weight(1f),
                        enabled = busy == null,
                        danger = tracking,
                        onClick = onToggleTracking
                    )
                    PrimaryButton(
                        label = if (busy == "capture") "…" else tr("Log one now", "今すぐ1点記録"),
                        modifier = Modifier.weight(1f),
                        enabled = busy == null,
                        plain = true,
                        onClick = onCaptureOnce
                    )
                }
            }
        }

        item {
            Card {
                SectionTitle(tr("Stored on this phone", "この端末に保存"))
                StatRow(
                    listOf(
                        "%,d".format(stats.total) to tr("points", "点"),
                        "%,d".format(stats.unsent) to tr("not uploaded", "未送信"),
                        Geo.formatDistance(walked) to tr("last ${points.size} pts", "直近 ${points.size} 点"),
                    )
                )
                if (stats.firstT != null) {
                    Note("${time(stats.firstT)} → ${time(stats.lastT)}")
                } else {
                    Note(tr("Nothing recorded yet.", "まだ記録がありません。"))
                }
            }
        }

        item {
            val bad = status.lastError.isNotEmpty() || status.unsent > 0
            Card(
                fill = if (bad) Hue.badBg else Hue.goodBg,
                edge = if (bad) Hue.badEdge else Hue.goodEdge
            ) {
                SectionTitle(tr("Upload", "送信"))
                Body(
                    tr("Last upload ", "最後の送信 ") + Geo.formatAgo(status.lastUploadAt) + "  ·  " +
                        (if (status.unsent == 0) tr("all sent", "すべて送信済み")
                        else tr("%,d queued", "未送信 %,d 点").format(status.unsent)) +
                        "  ·  " +
                        (if (settings.batchMode) tr("batches of ${settings.batchSize}", "${settings.batchSize} 点ずつ")
                        else tr("every fix", "1点ずつ"))
                )
                if (status.lastError.isNotEmpty()) {
                    Note(
                        status.lastError + if (status.blocked) tr("  (automatic retries paused)", "（自動の再送は止めています）") else "",
                        color = Color(0xFFFFB4B4)
                    )
                }
                if (!settings.canUpload) {
                    Note(tr("Uploads stay queued until the server ID and password are set in Settings.", "設定でサーバーの ID とパスワードを入れるまで、点は送らずに溜めておきます。"))
                }
                Row(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                    PrimaryButton(
                        label = if (busy == "flush") tr("Uploading…", "送信中…") else tr("Upload now", "今すぐ送信"),
                        modifier = Modifier.weight(1f),
                        enabled = busy == null,
                        onClick = onUploadNow
                    )
                }
            }
        }

        item {
            Text(
                tr("Recent points", "最近の点") + if (points.isNotEmpty()) tr(" (newest ${points.size})", "（新しい順 ${points.size} 点）") else "",
                color = Hue.text, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 6.dp, bottom = 6.dp)
            )
        }

        if (points.isEmpty()) {
            item {
                Body(tr("No points yet. Start recording, or tap “Log one now”.", "まだ点がありません。「記録を開始」するか「今すぐ1点記録」を押してください。"))
            }
        }

        items(points, key = { it.id }) { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(Geo.formatCoords(p.lat, p.lon), color = Hue.text, fontSize = 14.sp)
                    Text(
                        time(p.t) + (p.acc?.let { "  ±${it.toInt()} m" } ?: ""),
                        color = Hue.faint, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Text(
                    if (p.sent == 1) tr("sent", "送信済み") else tr("queued", "未送信"),
                    color = if (p.sent == 1) Hue.good else Hue.warn,
                    fontSize = 11.sp
                )
            }
            HorizontalDivider(color = Color(0xFF1F2328))
        }
    }
}

// ------------------------------------------------------------------ Map

@Composable
fun MapScreen(
    points: List<Point>,
    rangeKey: String,
    truncated: Boolean,
    maxDraw: Int,
    selected: Int,
    onRange: (String) -> Unit,
    onSelect: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            Pill(tr("Today", "今日"), rangeKey == "today") { onRange("today") }
            Pill(tr("7 days", "7日間"), rangeKey == "week") { onRange("week") }
            Pill(tr("All", "すべて"), rangeKey == "all") { onRange("all") }
        }

        if (points.isEmpty()) {
            Card {
                Body(tr("No points in this range yet. Once your location is recorded, the trail appears here.", "この期間の点はまだありません。位置を記録すると、ここに軌跡が出ます。"))
            }
            return@Column
        }

        Card {
            // 1.8 から国土地理院のモノクロ地図の上に描く。地図が出せないときは TrackMap が TrailCanvas に切り替える
            TrackMap(
                points = points,
                selected = selected,
                onSelect = onSelect,
                dots = true,
                endLabel = tr("Latest", "最新"),
                emptyText = tr("No points in this range yet.", "この期間の点はまだありません。"),
                heightDp = 360,
            )
        }

        Card {
            if (selected in points.indices) {
                val p = points[selected]
                Text(Geo.formatCoords(p.lat, p.lon), color = Hue.text, fontSize = 15.sp)
                Note(
                    time(p.t) +
                        (p.acc?.let { "  ·  ±${it.toInt()} m" } ?: "") +
                        "  ·  " + Geo.formatDistance(
                            Geo.distanceMeters(
                                LatLon(points.first().lat, points.first().lon),
                                LatLon(p.lat, p.lon)
                            )
                        ) + tr(" from the start", "（出発点から）") +
                        "  ·  " + (if (p.sent == 1) tr("uploaded", "送信済み") else tr("queued", "未送信"))
                )
            } else {
                Body(tr("Tap near a point on the map to inspect it.", "地図の点の近くをタップすると、その点の情報が出ます。"))
            }
        }

        Card {
            val direct = if (points.size > 1) Geo.distanceMeters(
                LatLon(points.first().lat, points.first().lon),
                LatLon(points.last().lat, points.last().lon)
            ) else 0.0
            val along = Geo.totalDistance(points.map { LatLon(it.lat, it.lon) })
            StatRow(
                listOf(
                    "%,d".format(points.size) to tr("points drawn", "描いた点"),
                    Geo.formatDistance(direct) to tr("start → now", "出発点→現在"),
                    Geo.formatDistance(along) to tr("along the trail", "軌跡に沿って"),
                )
            )
            Note(
                "${time(points.first().t)} → ${time(points.last().t)}" +
                    if (truncated) tr("  ·  showing only the newest $maxDraw points", "  ·  新しい $maxDraw 点だけ表示") else ""
            )
            Note(
                tr(
                    "The trail is drawn over a monochrome GSI map (Geospatial Information Authority of Japan). " +
                        "Without a connection the map images are missing and only the trail is drawn. " +
                        "Distance “along the trail” is the sum of the straight lines between stored points, " +
                        "so it reads shorter than the real walked distance.",
                    "軌跡は国土地理院のモノクロ地図の上に描いています。圏外では地図の画像が出ず、軌跡だけになります。" +
                        "「軌跡に沿って」は保存した点と点を直線で結んだ合計なので、実際に歩いた距離より短めに出ます。"
                )
            )
        }
    }
}

// --------------------------------------------------------------- Export

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportScreen(
    formatKey: String,
    range: ExportRange,
    counts: Map<ExportRange, Int>,
    busy: Boolean,
    progress: Pair<Int, Int>?,
    lastResult: String?,
    onFormat: (String) -> Unit,
    onRange: (ExportRange) -> Unit,
    onShare: () -> Unit,
    onSaveToDownloads: () -> Unit,
) {
    val n = counts[range] ?: 0
    val fmt = Formats.byKey(formatKey)

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp)) {
        Card {
            SectionTitle(tr("Format", "形式"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                Formats.all.forEach { f ->
                    Pill(f.label, formatKey == f.ext) { onFormat(f.ext) }
                }
            }
            Note(
                when (formatKey) {
                    "gpx" -> tr("Standard GPS track with a time on every point.", "すべての点に時刻が付いた標準の GPS 軌跡。")
                    "geojson" -> tr("One Point feature per fix, for map and GIS tools.", "1点ごとの Point。地図・GIS ツール向け。")
                    else -> tr("All fields, one row per point. Opens in any spreadsheet.", "全項目を1点1行で。表計算ソフトで開けます。")
                }
            )
        }

        Card {
            SectionTitle(tr("What to include", "書き出す範囲"))
            ExportRange.entries.forEach { r ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        ChoiceRow(
                            title = r.label,
                            subtitle = tr("%,d points", "%,d 点").format(counts[r] ?: 0),
                            selected = range == r,
                            onClick = { onRange(r) }
                        )
                    }
                }
            }
        }

        Card {
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.height(18.dp))
                    Text(
                        progress?.let { "%,d / %,d".format(it.first, it.second) } ?: tr("Preparing…", "準備中…"),
                        color = Hue.text, fontSize = 14.sp
                    )
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton(
                        label = if (n == 0) tr("Nothing to export", "書き出す点がありません") else tr("Share", "共有"),
                        modifier = Modifier.weight(1f),
                        enabled = n > 0,
                        onClick = onShare
                    )
                    PrimaryButton(
                        label = tr("Save to Downloads", "ダウンロードに保存"),
                        modifier = Modifier.weight(1f),
                        enabled = n > 0,
                        plain = true,
                        onClick = onSaveToDownloads
                    )
                }
                Note(
                    tr(
                        "“Share” hands the file to the Android share sheet (Drive, email, a file manager). " +
                            "“Save to Downloads” writes it straight into your Downloads folder. " +
                            "Exporting never deletes anything.",
                        "「共有」は Android の共有メニュー（ドライブ・メール・ファイル管理など）に渡します。" +
                            "「ダウンロードに保存」はダウンロードフォルダーへ直接書き込みます。書き出しても何も消えません。"
                    )
                )
            }
        }

        if (lastResult != null) {
            Card(fill = Hue.goodBg, edge = Hue.goodEdge) {
                SectionTitle(tr("Exported", "書き出しました"))
                Body(lastResult)
            }
        }

        Card {
            SectionTitle(tr("Columns in the CSV", "CSV の列"))
            Text(
                com.usepocket.geologger.export.CsvFormat.HEADER,
                color = Hue.dim, fontSize = 11.sp, lineHeight = 16.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
            Note(
                tr(
                    "Timestamps are the moment the phone took the fix. `uploaded` is 1 once the point " +
                        "has been accepted by the server.",
                    "時刻は端末が測位した時刻です。`uploaded` はサーバーが受け取った点で 1 になります。"
                )
            )
        }
    }
}

// ------------------------------------------------------------- Settings

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    s: Settings,
    version: String,
    onChange: (Settings, Boolean, Boolean) -> Unit,   // 設定 / サービス再起動 / 再送を促す
    onOpenSite: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onBatterySettings: () -> Unit,
    onPrune: () -> Unit,
    onDeleteAll: () -> Unit,
) {
    val clsError = Protocol.validateClassCode(s.classCode)
    val urlWarn = Protocol.checkUrl(s.serverUrl)

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp)) {
        Card {
            SectionTitle(tr("Server account", "サーバーのアカウント"))
            Field(
                tr("Upload URL", "送信先 URL"), s.serverUrl,
                { onChange(s.copy(serverUrl = it), false, true) },
                placeholder = Settings.DEFAULT_URL,
                keyboard = androidx.compose.ui.text.input.KeyboardType.Uri
            )
            if (urlWarn != null) Note(urlWarn, color = Hue.warn)
            Field("ID", s.userId, { onChange(s.copy(userId = it), false, true) }, placeholder = tr("required", "必須"))
            Field(tr("Password", "パスワード"), s.password, { onChange(s.copy(password = it), false, true) }, password = true, placeholder = tr("required", "必須"))
            Field(
                tr("Category code (blank, or exactly 3 characters)", "分類コード（空欄、またはちょうど3文字）"),
                s.classCode,
                { if (it.length <= 3) onChange(s.copy(classCode = it), false, true) },
                error = clsError,
                placeholder = tr("(not sent when blank)", "（空欄なら送りません）")
            )
            Note(tr("Stored on this phone only. The ID and password are sent with every upload, so use https.", "この端末の中だけに保存します。ID とパスワードは毎回の送信に含まれるので、https を使ってください。"))
            Spacer(Modifier.height(12.dp))
            Text(
                tr("Open the site that stores these points ↗", "点を保存しているサイトを開く ↗"),
                color = Hue.pick, fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp).fillMaxWidth()
                    .clickable(onClick = onOpenSite)
            )
        }

        Card {
            SectionTitle(tr("Sending", "送信のしかた"))
            ChoiceRow(
                tr("Send every fix", "1点ずつ送る"), tr("One request per point.", "1点ごとに1回送ります。"),
                !s.batchMode
            ) { onChange(s.copy(batchMode = false), false, true) }
            ChoiceRow(
                tr("Send in batches", "まとめて送る"), tr("Fewer requests, easier on the battery.", "送る回数が減り、電池にやさしくなります。"),
                s.batchMode
            ) { onChange(s.copy(batchMode = true), false, false) }

            if (s.batchMode) {
                Text(tr("Batch size", "まとめる点数"), color = Hue.dim, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5, 10, 15, 20, 25, 30, 40, 50).forEach { v ->
                        Pill("$v", s.batchSize == v) { onChange(s.copy(batchSize = v), false, false) }
                    }
                }
            }

            SwitchRow(
                tr("Send timestamps (t)", "時刻（t）も送る"),
                tr("Turn on only once the server accepts t. Until then every upload fails with 400.", "サーバーが t を受け付けるようになってからオンにしてください。それまでは送信がすべて 400 で失敗します。"),
                s.sendTime
            ) { onChange(s.copy(sendTime = it), false, true) }

            Note(
                if (s.batchMode)
                    tr(
                        "Points are held until ${s.batchSize} have piled up, then sent in one request. " +
                            "Standing still does not fill the batch, so a half-full batch waits until you " +
                            "move again — use “Upload now” on the Log tab to flush it.",
                        "${s.batchSize} 点たまるまで待ってから、1回で送ります。止まっているあいだは点が増えないので、" +
                            "途中までたまった分は動き出すまで待ちます。すぐ送るには「記録」タブの「今すぐ送信」を使ってください。"
                    )
                else
                    tr(
                        "Each new point is sent on its own, so the time recorded on the server stays close " +
                            "to the real fix time.",
                        "新しい点をその都度送るので、サーバーに残る時刻が実際の測位時刻に近くなります。"
                    )
            )
        }

        Card {
            SectionTitle(tr("Sending while walking", "歩行中の送信"))
            Note(
                tr(
                    "While you walk, fixes are taken every few seconds to measure the walk, so even the normal " +
                        "interval sends a point every time. This sets how often a point is sent to the server " +
                        "during a walk. The map on each walk still shows the detailed route.",
                    "歩いているあいだは歩行を測るために数秒ごとに測位するので、普段の間隔のままだと毎回きっちり" +
                        "点が送られます。歩行中にサーバーへ送る間隔をここで決めます。アプリの歩行の地図には、" +
                        "これとは別に詳しい道すじを残します。"
                )
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 10.dp)) {
                com.usepocket.geologger.walk.WALK_UPLOAD_CHOICES.forEach { v ->
                    Pill(if (v == 0) tr("Same as normal", "普段と同じ") else tr("Every $v min", "$v 分ごと"),
                        s.walkUploadMin == v) { onChange(s.copy(walkUploadMin = v), false, false) }
                }
            }
        }

        Card {
            SectionTitle(tr("Recording", "記録"))
            Text(tr("Minimum interval between fixes", "測位の最短間隔"), color = Hue.dim, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(30 to tr("30 s", "30秒"), 60 to tr("1 min", "1分"), 180 to tr("3 min", "3分"), 300 to tr("5 min", "5分"), 900 to tr("15 min", "15分")).forEach { (v, l) ->
                    Pill(l, s.intervalSec == v) { onChange(s.copy(intervalSec = v), true, false) }
                }
            }

            Text(tr("Minimum movement before a point is kept", "点を残す最小の移動距離"), color = Hue.dim, fontSize = 12.sp, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 10, 20, 30, 50, 100).forEach { v ->
                    Pill(if (v == 0) tr("Keep all", "すべて残す") else "$v m", s.minMoveM == v) { onChange(s.copy(minMoveM = v), true, false) }
                }
            }
            Note(
                tr(
                    "Measured from the last point that was kept, not from the previous fix — otherwise " +
                        "creeping along below the threshold would never record anything. “Keep all” stores " +
                        "every fix, including the jitter while you stand still.",
                    "直前の測位ではなく、最後に残した点からの距離で判定します（そうしないと、少しずつ動いた" +
                        "ときに何も残らないため）。「すべて残す」は止まっているときのぶれも含めて全部残します。"
                )
            )

            SwitchRow(
                tr("High accuracy", "高精度"),
                tr("Uses GPS only, ignoring the coarser network provider. Better fixes, shorter battery life.", "精度の低いネットワーク測位を使わず GPS だけにします。精度は上がり、電池の持ちは短くなります。"),
                s.highAccuracy
            ) { onChange(s.copy(highAccuracy = it), true, false) }

            SwitchRow(
                tr("Detect walks", "歩行を検知する"),
                tr(
                    "Reads the phone's step sensor. While you walk, a fix is taken every " +
                        "${com.usepocket.geologger.walk.WalkRules.FAST_INTERVAL_MS / 1000} s to measure " +
                        "the walk, then the normal interval comes back when you stop. Stored and uploaded " +
                        "points are unchanged. Walks can also be started by hand on the Walks tab.",
                    "端末の歩数センサーを読みます。歩いているあいだは歩行を測るため " +
                        "${com.usepocket.geologger.walk.WalkRules.FAST_INTERVAL_MS / 1000} 秒ごとに測位し、" +
                        "止まると元の間隔に戻ります。保存・送信する点は変わりません。" +
                        "「歩行」タブから手動で始めることもできます。"
                ),
                s.walkDetect
            ) { onChange(s.copy(walkDetect = it), true, false) }

            SwitchRow(
                tr("Announce walks by voice", "歩行の開始・終了を音声で知らせる"),
                tr(
                    "Says “Walk started” when a walk begins and “Walk ended”, with the distance and time, " +
                        "when it ends. Uses the phone's text-to-speech in the display language.",
                    "歩行が始まると「歩行を開始しました」、終わると距離と時間をつけて「歩行を終了しました」と" +
                        "読み上げます。端末の読み上げ機能を、表示言語で使います。"
                ),
                s.walkVoice
            ) { onChange(s.copy(walkVoice = it), false, false) }
        }

        WalkCriteriaCard(s.walkCriteria) { onChange(s.copy(walkCriteria = it), false, false) }

        Card {
            SectionTitle(tr("Stored data", "保存データ"))
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton(tr("Remove old uploaded", "古い送信済みを削除"), Modifier.weight(1f), plain = true, onClick = onPrune)
                PrimaryButton(tr("Delete all", "すべて削除"), Modifier.weight(1f), danger = true, onClick = onDeleteAll)
            }
            Note(tr("Exporting never deletes anything. Use these only to free up space.", "書き出しても何も消えません。これらは空き容量を作りたいときだけ使ってください。"))
        }

        Card {
            SectionTitle(tr("Android settings", "Android の設定"))
            Body(
                tr(
                    "Background logging needs location access set to “Allow all the time”. With " +
                        "“Only while using the app”, recording stops as soon as the screen goes off.",
                    "裏で記録するには、位置情報を「常に許可」にする必要があります。「アプリの使用中のみ」だと、" +
                        "画面が消えたとたんに記録が止まります。"
                )
            )
            Spacer(Modifier.height(12.dp))
            Text(
                tr("Open app permissions ↗", "アプリの権限を開く ↗"),
                color = Hue.pick, fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenAppSettings)
            )
            Spacer(Modifier.height(10.dp))
            Text(
                tr("Exclude from battery optimisation ↗", "電池の最適化の対象外にする ↗"),
                color = Hue.pick, fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onBatterySettings)
            )
            Note(
                tr(
                    "Some manufacturers (Xiaomi, Huawei and others) stop foreground services " +
                        "aggressively. If recording keeps dying, exclude this app from battery optimisation.",
                    "メーカーによっては（Xiaomi・Huawei など）記録中のサービスをすぐ止めてしまいます。" +
                        "記録が何度も止まるなら、このアプリを電池の最適化の対象外にしてください。"
                )
            )
        }

        Card {
            SectionTitle(tr("Language", "表示言語"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                listOf("auto" to tr("Phone setting", "端末に合わせる"), "en" to "English", "ja" to "日本語").forEach { (v, l) ->
                    Pill(l, s.lang == v) { onChange(s.copy(lang = v), false, false) }
                }
            }
        }

        Card {
            SectionTitle(tr("About", "このアプリについて"))
            Body("GeoLogger $version")
            Note(tr("Made by usePocket (usepocket.com)", "開発元: usePocket（usepocket.com）"))
        }
    }
}

/**
 * 自動で見つけた歩行を残す条件（1.5〜）。項目ごとに決まった選択肢から選ぶ（0 はオフ）。
 * 変えた条件はこれから終わる歩行に当たる。前に残った記録は歩行タブの「まとめて削除」で整理できる。
 */
@Composable
private fun WalkCriteriaCard(
    c: com.usepocket.geologger.walk.WalkCriteria,
    onChange: (com.usepocket.geologger.walk.WalkCriteria) -> Unit,
) {
    val W = com.usepocket.geologger.walk.WalkCriteria
    val off = tr("Off", "オフ")
    Card {
        SectionTitle(tr("Walk criteria", "歩行として残す条件"))
        Note(
            tr(
                "An automatically detected walk is kept only when it meets every condition below. " +
                    "Walks you start or end by hand are always kept. Speed and cadence leave out the time " +
                    "spent standing still.",
                "自動で見つけた歩行は、下の条件をすべて満たすときだけ残します。手動で始めた・終えた歩行は" +
                    "必ず残します。速度とピッチは、立ち止まっていた時間を除いて測ります。"
            )
        )
        CriteriaRow(tr("Minimum distance", "最低の距離"), W.DISTANCE_CHOICES, c.minDistanceM,
            { if (it == 0) off else Geo.formatDistance(it.toDouble()) }) { onChange(c.copy(minDistanceM = it)) }
        CriteriaRow(tr("Minimum time", "最低の時間"), W.DURATION_CHOICES, c.minDurationMin,
            { if (it == 0) off else tr("$it min", "${it}分") }) { onChange(c.copy(minDurationMin = it)) }
        CriteriaRow(tr("Slowest average speed", "平均速度の下限"), W.MIN_SPEED_CHOICES, c.minSpeedKmh,
            { if (it == 0) off else "$it km/h" }) { onChange(c.copy(minSpeedKmh = it)) }
        CriteriaRow(tr("Fastest average speed", "平均速度の上限"), W.MAX_SPEED_CHOICES, c.maxSpeedKmh,
            { if (it == 0) off else "$it km/h" }) { onChange(c.copy(maxSpeedKmh = it)) }
        CriteriaRow(tr("Shortest stride", "歩幅の下限"), W.MIN_STRIDE_CHOICES, c.minStrideCm,
            { if (it == 0) off else "$it cm" }) { onChange(c.copy(minStrideCm = it)) }
        CriteriaRow(tr("Longest stride", "歩幅の上限"), W.MAX_STRIDE_CHOICES, c.maxStrideCm,
            { if (it == 0) off else "${it / 100.0} m" }) { onChange(c.copy(maxStrideCm = it)) }
        CriteriaRow(tr("Lowest cadence (steps a minute)", "ピッチの下限（1分の歩数）"), W.CADENCE_CHOICES, c.minCadence,
            { if (it == 0) off else tr("$it /min", "$it 歩/分") }) { onChange(c.copy(minCadence = it)) }
        Note(
            tr(
                "Without GPS (indoors, underground) only time, distance estimated from steps, and cadence are checked. " +
                    "New criteria apply to walks that end from now on; older walks that no longer meet them can " +
                    "be removed together on the Walks tab.",
                "GPS が取れない歩行（屋内・地下）は、時間・歩数から見積もった距離・ピッチだけで判断します。" +
                    "変えた条件はこれから終わる歩行に当たります。前に残った記録で条件に合わないものは、" +
                    "歩行タブからまとめて削除できます。"
            )
        )
        if (c != W.DEFAULT) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                PrimaryButton(tr("Back to defaults", "既定値に戻す"), Modifier.weight(1f), plain = true,
                    onClick = { onChange(W.DEFAULT) })
            }
        }
    }
}

@Composable
private fun CriteriaRow(
    label: String,
    choices: List<Int>,
    value: Int,
    text: (Int) -> String,
    onPick: (Int) -> Unit,
) {
    Text(label, color = Hue.dim, fontSize = 13.sp, modifier = Modifier.padding(top = 16.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 8.dp)) {
        // 設定ファイルに選択肢以外の値が入っていても、選べる形で見せる
        (if (value in choices) choices else (choices + value).sorted()).forEach { v ->
            Pill(text(v), value == v) { onPick(v) }
        }
    }
}
