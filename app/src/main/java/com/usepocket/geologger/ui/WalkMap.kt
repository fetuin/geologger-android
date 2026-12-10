package com.usepocket.geologger.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.usepocket.geologger.data.Point
import com.usepocket.geologger.i18n.tr
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/** 地図の状態（画面の下に出して、表示されないときの手がかりにする） */
private sealed interface MapState {
    data object Loading : MapState
    data class Shown(val n: Int, val size: String = "") : MapState
    data class Failed(val why: String) : MapState
}

/** 同梱の Leaflet と地図ページを1枚の HTML にまとめる（道すじのデータも埋め込む） */
private fun buildMapHtml(ctx: Context, payload: String): String {
    fun asset(name: String) = ctx.assets.open("map/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
    return asset("walkmap.html")
        .replace("<link rel=\"stylesheet\" href=\"leaflet.css\">", "<style>\n" + asset("leaflet.css") + "\n</style>")
        .replace("<script src=\"leaflet.js\"></script>", "<script>\n" + asset("leaflet.js") + "\n</script>")
        .replace("</body>", "<script>showTrack($payload);</script>\n</body>")
}

/**
 * 歩行1回の軌跡を国土地理院の地図に描く（1.6〜、1.7 で作り直し）。
 *
 * 1.6 では assets の HTML を file:// で開いてから showTrack を呼んでいたが、実機で地図が出なかった。
 * 1.7 からは Leaflet・地図ページ・道すじを1枚の HTML にまとめ、https の仮の基準 URL で直接読み込む
 * （ファイルの読み込み許可や、読み込み完了を待つタイミングに左右されない）。
 *
 * それでも 8 秒たって地図が出ないかエラーになったら、アプリ内蔵の描画（地図画像なし）で道すじを出し、
 * 理由を下に書く。圏外のときは地図画像が出ず、暗い背景に道すじだけが出る（これは正常）。
 */
@Composable
fun WalkMap(points: List<Point>, modifier: Modifier = Modifier) = TrackMap(points, modifier)

/**
 * 軌跡を国土地理院の地図（モノクロ）に描く。歩行の詳細（WalkMap）と地図タブ（1.8〜）で使う。
 * @param points 古い順
 * @param onSelect 渡すと、地図をタップしていちばん近い点を選べる（地図タブ）
 * @param dots 記録した点ごとに小さな丸を描く（地図タブ）
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun TrackMap(
    points: List<Point>,
    modifier: Modifier = Modifier,
    selected: Int = -1,
    onSelect: ((Int) -> Unit)? = null,
    dots: Boolean = false,
    endLabel: String = tr("End", "ゴール"),
    emptyText: String = tr("No location was recorded for this walk.", "この歩行の位置は記録されていません。"),
    heightDp: Int = 320,
) {
    val ctx = LocalContext.current
    val pick by rememberUpdatedState(onSelect)
    val payload = remember(points, dots, endLabel, emptyText, onSelect != null) {
        JSONObject().apply {
            put("pts", JSONArray().apply {
                points.forEach { p -> put(JSONArray().put(p.lat).put(p.lon)) }
            })
            put("startLabel", tr("Start", "スタート"))
            put("endLabel", endLabel)
            put("empty", emptyText)
            put("dots", dots)
            put("pickable", onSelect != null)
        }.toString()
    }
    var shownSelected by remember { mutableStateOf(-1) }
    var state by remember { mutableStateOf<MapState>(MapState.Loading) }
    // 最初に読み込んだあとは、道すじだけ差し替える（歩行中は 10 秒ごとに増える）
    var loadedPayload by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        delay(8_000)
        if (state == MapState.Loading) state = MapState.Failed(tr("timed out", "時間切れ"))
    }

    Column(modifier.fillMaxWidth()) {
        val failed = state as? MapState.Failed
        if (failed != null && points.isNotEmpty()) {
            // 代わりにアプリ内蔵の描画で道すじを出す
            TrailCanvas(points = points, selected = selected, onSelect = { onSelect?.invoke(it) })
        } else {
            Box(Modifier.fillMaxWidth().height(heightDp.dp)) {
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(heightDp.dp),
                    factory = { c ->
                        WebView(c).apply {
                            // Compose の中では既定で「中身に合わせる」大きさになり、ページの高さ 100% が 0 になる。
                            // 欄いっぱいにしておく（1.6〜1.7 で地図が真っ黒だった原因）
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            setBackgroundColor(android.graphics.Color.rgb(0x0E, 0x0F, 0x11))
                            webChromeClient = object : WebChromeClient() {
                                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                                    val msg = m.message() ?: return false
                                    when {
                                        msg.startsWith("GLMAP-PICK") -> {
                                            val i = msg.removePrefix("GLMAP-PICK").trim().toIntOrNull() ?: -1
                                            shownSelected = i
                                            pick?.invoke(i)
                                        }
                                        msg.startsWith("GLMAP-OK") ->
                                            state = MapState.Shown(msg.removePrefix("GLMAP-OK").trim().toIntOrNull() ?: 0)
                                        msg.startsWith("GLMAP-SIZE") -> {
                                            // 地図の大きさ。高さがほとんど無ければ見えていないので、内蔵の描画に切り替える
                                            val size = msg.removePrefix("GLMAP-SIZE").trim()
                                            val h = Regex("""^\d+x(\d+)""").find(size)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                                            val cur = state
                                            state = if (h < 50) MapState.Failed("map size $size")
                                            else if (cur is MapState.Shown) cur.copy(size = size) else cur
                                        }
                                        msg.startsWith("GLMAP-ERR") && state !is MapState.Shown ->
                                            state = MapState.Failed(msg.removePrefix("GLMAP-ERR").trim().take(120))
                                    }
                                    return false
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                                    // 地図画像（タイル）が取れないのは圏外などでよくあるので、ページ本体の失敗だけを扱う
                                    if (req.isForMainFrame) state = MapState.Failed(err.description?.toString() ?: "load error")
                                }

                                // 帰属表示のリンクなどはブラウザで開き、この WebView では外のページを開かない
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    val u = request.url
                                    if (u.scheme == "http" || u.scheme == "https") {
                                        runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u.toString()))) }
                                    }
                                    return true
                                }
                            }
                            setOnTouchListener { v, e ->
                                when (e.actionMasked) {
                                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                                        v.parent?.requestDisallowInterceptTouchEvent(true)
                                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                                        v.parent?.requestDisallowInterceptTouchEvent(false)
                                }
                                false
                            }
                            val html = runCatching { buildMapHtml(c, payload) }
                                .onFailure { state = MapState.Failed("asset: ${it.message}") }
                                .getOrNull()
                            if (html != null) {
                                // 基準 URL を https にしておくと、地図画像（https）の読み込みで混在扱いにならない
                                loadDataWithBaseURL("https://geologger.usepocket.local/", html, "text/html", "UTF-8", null)
                                loadedPayload = payload
                            }
                        }
                    },
                    update = { view ->
                        if (loadedPayload != null && loadedPayload != payload && state is MapState.Shown) {
                            loadedPayload = payload
                            view.evaluateJavascript("showTrack($payload)", null)
                            shownSelected = -1
                        }
                        // 画面側で選んだ点（または解除）を地図にも反映する
                        if (state is MapState.Shown && selected != shownSelected) {
                            shownSelected = selected
                            view.evaluateJavascript("select($selected)", null)
                        }
                    }
                )
            }
        }
        Note(
            when (val s = state) {
                MapState.Loading -> tr("Loading the map…", "地図を読み込んでいます…")
                is MapState.Shown -> tr(
                    "${s.n} points. Yellow is the start and red the ${endLabel.lowercase()}" +
                        (if (onSelect != null) "; tap the map to inspect a point" else "") +
                        ". Map: GSI tiles (Geospatial Information Authority of Japan); without a connection only the route is drawn.",
                    "${s.n} 点。黄色がスタート、赤が${endLabel}" +
                        (if (onSelect != null) "で、地図をタップするとその点の情報が出ます" else "です") +
                        "。地図は国土地理院の地理院タイルで、圏外では道すじだけが出ます。"
                ) + if (s.size.isNotEmpty()) "  [${s.size}]" else ""
                is MapState.Failed -> tr(
                    "The map could not be shown (${s.why}), so the route is drawn without a map. " +
                        "Please tell the developer this message.",
                    "地図を表示できなかったため（${s.why}）、地図なしで道すじを描いています。" +
                        "このメッセージを開発者に伝えてください。"
                )
            },
            color = if (state is MapState.Failed) Hue.warn else Hue.faint
        )
    }
}
