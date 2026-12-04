package com.usepocket.geologger.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.usepocket.geologger.data.Point
import com.usepocket.geologger.i18n.tr
import org.json.JSONArray
import org.json.JSONObject

/**
 * 歩行1回の軌跡を国土地理院の地図に描く（1.6〜）。
 * WebView に同梱の Leaflet（assets/map/walkmap.html）を開き、読み込みが済んだら showTrack を呼ぶ。
 * 地図の画像だけネットから取る。圏外なら暗い背景に軌跡だけが出る。
 *
 * 地図を指で動かせるよう、触れているあいだは外側のスクロールに指を渡さない。
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun WalkMap(points: List<Point>, modifier: Modifier = Modifier) {
    val payload = remember(points) {
        JSONObject().apply {
            put("pts", JSONArray().apply {
                points.forEach { p -> put(JSONArray().put(p.lat).put(p.lon)) }
            })
            put("startLabel", tr("Start", "スタート"))
            put("endLabel", tr("End", "ゴール"))
            put("empty", tr("No location was recorded for this walk.", "この歩行の位置は記録されていません。"))
        }.toString()
    }

    AndroidView(
        modifier = modifier.fillMaxWidth().height(320.dp),
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = false
                settings.allowFileAccess = true          // assets を開くため
                settings.allowContentAccess = false
                setBackgroundColor(android.graphics.Color.parseColor("#0E0F11"))
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) {
                        (view.tag as? String)?.let { view.evaluateJavascript("showTrack($it)", null) }
                        view.setTag(TAG_READY, true)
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
                tag = payload
                loadUrl("file:///android_asset/map/walkmap.html")
            }
        },
        update = { view ->
            if (view.tag != payload) {
                view.tag = payload
                if (view.getTag(TAG_READY) == true) view.evaluateJavascript("showTrack($payload)", null)
            }
        }
    )
}

private val TAG_READY = com.usepocket.geologger.R.id.walk_map_ready
