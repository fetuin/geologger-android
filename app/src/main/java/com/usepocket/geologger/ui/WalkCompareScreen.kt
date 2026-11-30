package com.usepocket.geologger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.usepocket.geologger.data.Walk
import com.usepocket.geologger.geo.Geo
import com.usepocket.geologger.i18n.I18n
import com.usepocket.geologger.i18n.tr
import com.usepocket.geologger.walk.Metric
import com.usepocket.geologger.walk.WalkFormat
import com.usepocket.geologger.walk.WalkSample
import com.usepocket.geologger.walk.WalkSeries
import com.usepocket.geologger.walk.XAxis
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 凡例などに出す歩行の名前「11/30 08:12」 */
internal fun walkShortLabel(w: Walk): String =
    SimpleDateFormat(if (I18n.ja) "M/d HH:mm" else "MM/dd HH:mm", Locale.US).format(Date(w.startT * 1000))

internal fun metricFormat(m: Metric): (Double) -> String = when (m) {
    Metric.SPEED -> { v -> String.format(Locale.US, "%.1f km/h", v) }
    Metric.STRIDE -> { v -> String.format(Locale.US, "%.2f m", v) }
    Metric.CADENCE -> { v -> String.format(Locale.US, "%.0f", v) + tr(" /min", " 歩/分") }
}

internal fun metricName(m: Metric): String = when (m) {
    Metric.SPEED -> tr("Speed", "速度")
    Metric.STRIDE -> tr("Stride", "歩幅")
    Metric.CADENCE -> tr("Cadence", "ピッチ")
}

/**
 * 最近の歩行の推移を重ねて比べる（1.5〜）。横軸は歩き始めからの距離か時間、縦軸は速度・歩幅・ピッチ。
 * 色の見分けがつくのは3本までなので、重ねるのは3回分まで（既定は直近の3回）。
 * 色は選んだ歩行についていく（ほかを外しても色は変わらない）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WalkCompareScreen(
    /** 比べられる歩行（終わっていて、GPS と途中経過のあるもの）。新しい順 */
    candidates: List<Walk>,
    loadSamples: suspend (List<Long>) -> Map<Long, List<WalkSample>>,
    onBack: () -> Unit,
) {
    var axis by remember { mutableStateOf(XAxis.DISTANCE) }
    var metric by remember { mutableStateOf(Metric.SPEED) }
    // 3つの色の枠。null は空き
    val slots = remember(candidates.map { it.id }.take(3)) {
        mutableStateListOf<Long?>().apply {
            val first = candidates.take(SeriesColors.size).map { it.id }
            for (i in SeriesColors.indices) add(first.getOrNull(i))
        }
    }
    var full by remember { mutableStateOf(false) }

    val chosen = slots.filterNotNull()
    val samples by produceState(emptyMap<Long, List<WalkSample>>(), chosen.toSet()) {
        value = if (chosen.isEmpty()) emptyMap() else loadSamples(chosen)
    }
    val byId = candidates.associateBy { it.id }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            PrimaryButton(tr("‹ Walks", "‹ 歩行の一覧"), plain = true, onClick = onBack)
        }

        Card {
            SectionTitle(tr("Compare recent walks", "最近の歩行を比べる"))
            Text(tr("Across", "横軸"), color = Hue.dim, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                Pill(tr("Distance", "距離"), axis == XAxis.DISTANCE) { axis = XAxis.DISTANCE }
                Pill(tr("Time", "時間"), axis == XAxis.TIME) { axis = XAxis.TIME }
            }
            Text(tr("Show", "縦軸"), color = Hue.dim, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                Metric.entries.forEach { m -> Pill(metricName(m), metric == m) { metric = m } }
            }
        }

        Card {
            val walks = slots.mapIndexedNotNull { i, id -> id?.let { byId[it] }?.let { i to it } }
            // 区間の長さはいちばん長い歩行に合わせてそろえる
            val bucket = when (axis) {
                XAxis.TIME -> WalkSeries.bucketSec(walks.maxOfOrNull { it.second.endT - it.second.startT } ?: 600).toDouble()
                XAxis.DISTANCE -> WalkSeries.bucketM(walks.maxOfOrNull { it.second.distM } ?: 1000.0)
            }
            val series = walks.map { (i, w) ->
                ChartSeries(
                    walkShortLabel(w),
                    SeriesColors[i],
                    samples[w.id]?.let { WalkSeries.profile(it, w.startT, w.endT, axis, metric, bucket) } ?: emptyList()
                )
            }
            val mins = bucket / 60
            val minsText = if (mins == Math.floor(mins)) mins.toInt().toString() else String.format(Locale.US, "%.1f", mins)
            val stepText = if (axis == XAxis.DISTANCE) "${bucket.toInt()} m" else "$minsText min"
            val stepTextJa = if (axis == XAxis.DISTANCE) "${bucket.toInt()} m" else "$minsText 分"
            if (series.isEmpty()) {
                Note(tr("Pick up to three walks below.", "下の一覧から3回分まで選んでください。"))
            } else {
                MultiLineChart(
                    title = metricName(metric),
                    series = series,
                    format = metricFormat(metric),
                    xFormat = if (axis == XAxis.DISTANCE) ::kmLabel else ::minutesLabel,
                    minXMax = if (axis == XAxis.DISTANCE) 0.5 else 1.0,
                )
                Note(
                    tr(
                        "Measured from the start of each walk. Touch or drag along the chart to read every walk " +
                            "at that point. Each point is the average over " +
                            stepText +
                            "; time spent standing still lowers the speed and cadence of that stretch.",
                        "それぞれの歩き始めからの推移です。グラフに触れる・なぞると、その位置での各回の値が出ます。" +
                            "1点は " +
                            stepTextJa +
                            "ごとの平均で、立ち止まった区間は速度とピッチが下がります。"
                    )
                )
            }
        }

        Card {
            SectionTitle(tr("Walks to compare", "比べる歩行"))
            Note(
                if (full) tr("Up to three walks at a time. Tap a selected walk to take it off first.",
                    "一度に比べられるのは3回分までです。先に選んでいるものをタップして外してください。")
                else tr("Tap to add or remove. Walks from before version 1.3, and walks without GPS, cannot be charted.",
                    "タップで追加・解除します。1.3 より前の歩行と、GPS が取れなかった歩行はグラフにできません。"),
                color = if (full) Hue.warn else Hue.faint
            )
            if (candidates.isEmpty()) {
                Body(tr("No walks to compare yet.", "比べられる歩行はまだありません。"))
            }
            candidates.forEach { w ->
                val slot = slots.indexOf(w.id)
                val (m, est) = WalkFormat.distance(w.distM, w.fixes, w.steps)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (slot >= 0) {
                                slots[slot] = null; full = false
                            } else {
                                val free = slots.indexOf(null)
                                if (free >= 0) { slots[free] = w.id; full = false } else full = true
                            }
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(16.dp)
                            .background(if (slot >= 0) SeriesColors[slot] else Color.Transparent, RoundedCornerShape(3.dp))
                            .border(1.dp, if (slot >= 0) SeriesColors[slot] else Hue.faint, RoundedCornerShape(3.dp))
                    )
                    Text("  " + walkShortLabel(w), color = Hue.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Text(
                        (if (est) "~" else "") + Geo.formatDistance(m) + "  ·  " + WalkFormat.duration(w.durationMs),
                        color = Hue.dim, fontSize = 12.sp
                    )
                }
            }
        }
    }
}
