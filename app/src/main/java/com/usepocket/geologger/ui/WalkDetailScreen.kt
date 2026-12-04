package com.usepocket.geologger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.usepocket.geologger.data.Walk
import com.usepocket.geologger.geo.Geo
import com.usepocket.geologger.i18n.tr
import com.usepocket.geologger.walk.WalkDays
import com.usepocket.geologger.walk.WalkFormat
import com.usepocket.geologger.walk.WalkSample
import com.usepocket.geologger.walk.WalkSeries
import java.util.Locale

/**
 * 歩行1回の詳細。距離・時間・平均速度・歩数・平均歩幅・ピッチ（1分あたりの歩数）と、
 * 速度・歩幅の推移グラフ（目盛りが違うので2枚に分ける）。ここから消せる。
 */
@Composable
fun WalkDetailScreen(
    walk: Walk,
    /** その日の何回目か */
    number: Int,
    samples: List<WalkSample>,
    /** 地図に描く位置。詳しい軌跡が無い歩行（1.6 より前）は、その時間に保存した点 */
    track: List<com.usepocket.geologger.data.Point> = emptyList(),
    /** track が詳しい軌跡か（false なら保存した点で代わりに描いている） */
    detailedTrack: Boolean = true,
    onBack: () -> Unit,
    onDelete: () -> Unit,
    onEnd: () -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    val (meters, estimated) = WalkFormat.distance(walk.distM, walk.fixes, walk.steps)
    val stride = WalkSeries.avgStride(walk.distM, walk.fixes, walk.steps)
    val cadence = WalkSeries.cadence(walk.steps, walk.durationMs)
    val series = WalkSeries.build(samples, walk.startT, walk.endT)
    val gps = walk.fixes >= 3

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            PrimaryButton(tr("‹ Walks", "‹ 歩行の一覧"), plain = true, onClick = onBack)
        }

        Card {
            Text(
                dayLabel(WalkDays.dayStart(walk.startT)) + "  ·  " + ordinal(number),
                color = Hue.text, fontSize = 18.sp, fontWeight = FontWeight.Bold
            )
            Note(
                hm(walk.startT) + " – " + (if (walk.done) hm(walk.endT) else tr("now", "現在")) +
                    (if (walk.manual) tr("  ·  started or ended by hand", "  ·  手動") else "") +
                    (if (!walk.done) tr("  ·  in progress", "  ·  記録中") else "")
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Figure((if (estimated) "~" else "") + Geo.formatDistance(meters), tr("distance", "距離"), Modifier.weight(1f))
                Figure(WalkFormat.duration(walk.durationMs), tr("time", "時間"), Modifier.weight(1f))
                Figure(WalkFormat.speed(meters, walk.durationMs), tr("avg speed", "平均速度"), Modifier.weight(1f))
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Figure("%,d".format(walk.steps), tr("steps", "歩数"), Modifier.weight(1f))
                Figure(WalkFormat.stride(stride), tr("avg stride", "平均歩幅"), Modifier.weight(1f))
                Figure(WalkFormat.cadence(cadence), tr("cadence", "ピッチ"), Modifier.weight(1f))
            }
            if (!gps) {
                Note(
                    tr(
                        "GPS was hardly available on this walk, so the distance is estimated from your steps " +
                            "and the stride cannot be measured.",
                        "この歩行では GPS がほとんど取れなかったため、距離は歩数からの見積もりで、歩幅は測れていません。"
                    ),
                    color = Hue.warn
                )
            } else if (walk.steps == 0) {
                Note(
                    tr(
                        "No steps were counted (the step sensor was off or not allowed), so the stride cannot be measured.",
                        "歩数を数えられなかった（歩数センサーがオフか未許可）ため、歩幅は測れていません。"
                    ),
                    color = Hue.warn
                )
            }
        }

        Card {
            Text(tr("Route", "道すじ"), color = Hue.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            WalkMap(track, Modifier.padding(top = 8.dp))
            Note(
                if (track.isNotEmpty() && !detailedTrack) tr(
                    "This walk is from before version 1.6, so only the points stored for the server are drawn.",
                    "1.6 より前の歩行なので、サーバー用に保存した点だけで描いています。"
                ) else tr(
                    "Yellow is the start and red the end. Map: GSI tiles (Geospatial Information Authority of Japan); " +
                        "without a connection only the route is drawn.",
                    "黄色がスタート、赤がゴールです。地図は国土地理院の地理院タイルで、圏外では道すじだけが出ます。"
                )
            )
        }

        if (gps) {
            Card {
                LineChart(
                    title = tr("Speed", "速度"),
                    points = series.speed,
                    format = { String.format(Locale.US, "%.1f km/h", it) },
                )
            }
            if (walk.steps > 0) {
                Card {
                    LineChart(
                        title = tr("Stride", "歩幅"),
                        points = series.stride,
                        format = { String.format(Locale.US, "%.2f m", it) },
                    )
                }
                Card {
                    LineChart(
                        title = tr("Cadence", "ピッチ"),
                        points = series.cadence,
                        format = metricFormat(com.usepocket.geologger.walk.Metric.CADENCE),
                    )
                }
            }
            Note(
                tr(
                    "Touch or drag along a chart to read a value. Each point is ${bucketLabel(series.bucketSec)}. " +
                        "Stride is the distance covered divided by the steps taken; stretches with too few " +
                        "steps are left out.",
                    "グラフに触れる・なぞると値が出ます。1点は${bucketLabel(series.bucketSec)}です。" +
                        "歩幅は進んだ距離を歩数で割ったもので、歩数が少なすぎる区間は出していません。"
                )
            )
        }

        Card {
            if (walk.done) {
                PrimaryButton(
                    tr("Delete this walk", "この歩行を削除"),
                    Modifier.fillMaxWidth(), danger = true, onClick = { confirm = true }
                )
                Note(tr("Only this walk record is deleted. Stored location points are not touched.",
                    "消えるのはこの歩行の記録だけです。記録した位置の点はそのまま残ります。"))
            } else {
                PrimaryButton(tr("End walk", "歩行を終了"), Modifier.fillMaxWidth(), danger = true, onClick = onEnd)
                Note(tr("End the walk first to delete it.", "削除するには、先に歩行を終了してください。"))
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(tr("Delete this walk?", "この歩行を削除しますか？")) },
            text = {
                Text(
                    tr(
                        "${ordinal(number)} on ${dayLabel(WalkDays.dayStart(walk.startT))} " +
                            "(${Geo.formatDistance(meters)}) will be removed. This cannot be undone.",
                        "${dayLabel(WalkDays.dayStart(walk.startT))}の${ordinal(number)}" +
                            "（${Geo.formatDistance(meters)}）を削除します。元に戻せません。"
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = { confirm = false; onDelete() }) {
                    Text(tr("Delete", "削除"), color = Hue.bad)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(tr("Cancel", "キャンセル")) }
            },
            containerColor = Hue.card,
            titleContentColor = Hue.text,
            textContentColor = Hue.dim,
        )
    }
}
