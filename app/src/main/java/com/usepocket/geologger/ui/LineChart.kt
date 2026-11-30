package com.usepocket.geologger.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.usepocket.geologger.i18n.tr
import com.usepocket.geologger.walk.SeriesPoint
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * 重ねて描く線の色。どの2色の組み合わせでも色覚の違いで見分けられるのは3色まで
 * （dataviz の検証スクリプトでカードの背景 #171A1D に対して確認済み）。だから重ねるのは3本まで。
 */
val SeriesColors = listOf(Color(0xFF338CED), Color(0xFFE76624), Color(0xFF00A888))

/** グラフの1本 */
data class ChartSeries(val label: String, val color: Color, val points: List<SeriesPoint>)

/** 目盛りの上限を 1・2・2.5・5・10 × 10^n のきりの良い値に丸める */
private fun niceMax(v: Double): Double {
    if (v <= 0) return 1.0
    val p = 10.0.pow(floor(log10(v)))
    val f = v / p
    val n = when {
        f <= 1 -> 1.0
        f <= 2 -> 2.0
        f <= 2.5 -> 2.5
        f <= 5 -> 5.0
        else -> 10.0
    }
    return n * p
}

/** 横軸の目盛り「12 min」「12 分」 */
fun minutesLabel(x: Double): String = String.format(Locale.US, "%.0f", x) + tr(" min", " 分")

/** 横軸の目盛り「1.5 km」 */
fun kmLabel(x: Double): String =
    if (x < 10) String.format(Locale.US, "%.1f km", x) else String.format(Locale.US, "%.0f km", x)

/** 1本だけの折れ線グラフ（凡例なし。題名が系列名を兼ねる） */
@Composable
fun LineChart(
    title: String,
    points: List<SeriesPoint>,
    format: (Double) -> String,
    modifier: Modifier = Modifier,
    color: Color = Hue.pick,
    xFormat: (Double) -> String = ::minutesLabel,
    minXMax: Double = 1.0,
) = MultiLineChart(title, listOf(ChartSeries(title, color, points)), format, modifier, xFormat, minXMax)

/**
 * 折れ線グラフ。縦軸は 0 から。値の無い点（null）で線を切る。
 * 指で触れた・なぞった位置の値を、線ごとに上に出す。2本以上なら凡例を出す（色だけに頼らない）。
 * @param minXMax 横軸の右端の最小値（短い歩行でも目盛りが潰れないように）
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MultiLineChart(
    title: String,
    series: List<ChartSeries>,
    format: (Double) -> String,
    modifier: Modifier = Modifier,
    xFormat: (Double) -> String = ::minutesLabel,
    minXMax: Double = 1.0,
) {
    val all = series.flatMap { s -> s.points.mapNotNull { it.value } }
    var pickedX by remember(series) { mutableStateOf<Double?>(null) }
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = Hue.faint, fontSize = 10.sp)
    val multi = series.size > 1

    val xMax = (series.flatMap { it.points }.maxOfOrNull { it.x } ?: minXMax).coerceAtLeast(minXMax)
    val yTop = niceMax((all.maxOrNull() ?: 0.0) * 1.1)

    /** 触れた x にいちばん近い、値のある点（線ごと）。遠すぎる点は出さない */
    fun nearest(s: ChartSeries, x: Double): SeriesPoint? =
        s.points.filter { it.value != null }.minByOrNull { abs(it.x - x) }
            ?.takeIf { !multi || abs(it.x - x) <= xMax / 12 }

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(title, color = Hue.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            val head = pickedX?.let { x ->
                if (multi) xFormat(x)
                else {
                    val p = nearest(series[0], x)
                    xFormat(p?.x ?: x) + "  ·  " + (p?.value?.let(format) ?: "--")
                }
            } ?: if (!multi && all.isNotEmpty()) tr("average ", "平均 ") + format(all.average()) else ""
            Text(head, color = if (pickedX != null) Hue.text else Hue.dim, fontSize = 12.sp)
        }

        if (multi) {
            // 凡例。触れているあいだは、その位置での値も並べる
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(top = 6.dp)
            ) {
                series.forEach { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(s.color, RoundedCornerShape(2.dp)))
                        val v = pickedX?.let { nearest(s, it)?.value }
                        Text(
                            "  " + s.label + if (pickedX != null) "  " + (v?.let(format) ?: "--") else "",
                            color = Hue.text, fontSize = 12.sp
                        )
                    }
                }
            }
        }

        if (all.isEmpty()) {
            Note(tr("Not enough data for this chart.", "このグラフに使えるデータがありません。"))
            return@Column
        }

        val desc = series.joinToString(" ") { s ->
            val v = s.points.mapNotNull { it.value }
            if (v.isEmpty()) "${s.label}: --"
            else tr(
                "${s.label}: lowest ${format(v.min())}, highest ${format(v.max())}, average ${format(v.average())}.",
                "${s.label}：最低 ${format(v.min())}、最高 ${format(v.max())}、平均 ${format(v.average())}。"
            )
        }

        Canvas(
            Modifier
                .fillMaxWidth()
                .height(if (multi) 190.dp else 150.dp)
                .padding(top = 8.dp)
                .semantics { contentDescription = "$title. $desc" }
                .pointerInput(series) {
                    val left = 40.dp.toPx()
                    detectTapGestures {
                        val w = size.width - left
                        if (w > 0) pickedX = ((it.x - left) / w).coerceIn(0f, 1f) * xMax
                    }
                }
                .pointerInput(series) {
                    val left = 40.dp.toPx()
                    detectHorizontalDragGestures { change, _ ->
                        val w = size.width - left
                        if (w > 0) pickedX = ((change.position.x - left) / w).coerceIn(0f, 1f) * xMax
                    }
                }
        ) {
            val left = 40.dp.toPx()
            val bottom = 18.dp.toPx()
            val plotW = size.width - left
            val plotH = size.height - bottom
            fun xOf(x: Double) = left + (x / xMax * plotW).toFloat()
            fun yOf(v: Double) = (plotH - v / yTop * plotH).toFloat()

            // 目盛り線は控えめに（0・半分・上限の3本）
            for (f in listOf(0.0, 0.5, 1.0)) {
                val y = yOf(yTop * f)
                drawLine(Hue.cardEdge, Offset(left, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                val t = measurer.measure(format(yTop * f), labelStyle)
                drawText(t, topLeft = Offset(left - t.size.width - 6.dp.toPx(), y - t.size.height / 2f))
            }
            for (x in listOf(0.0, xMax / 2, xMax)) {
                val t = measurer.measure(xFormat(x), labelStyle)
                val px = (xOf(x) - t.size.width / 2f).coerceIn(left, size.width - t.size.width)
                drawText(t, topLeft = Offset(px, plotH + 3.dp.toPx()))
            }

            // 線。値の無い点で切る。前後がつながらない1点は小さな点で出す
            val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            for (s in series) {
                val pts = s.points
                var path = Path()
                var run = 0
                var lastIdx = -1
                fun flush() {
                    if (run == 1) {
                        val p = pts[lastIdx]
                        drawCircle(s.color, 3.dp.toPx(), Offset(xOf(p.x), yOf(p.value!!)))
                    } else if (run > 1) {
                        drawPath(path, s.color, style = stroke)
                    }
                    path = Path(); run = 0
                }
                pts.forEachIndexed { i, p ->
                    val v = p.value
                    if (v == null) {
                        flush()
                    } else {
                        val o = Offset(xOf(p.x), yOf(v))
                        if (run == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
                        run++; lastIdx = i
                    }
                }
                flush()
            }

            // 触れている位置。重なった印は背景色の縁で分ける
            pickedX?.let { x ->
                val cx = if (multi) xOf(x) else nearest(series[0], x)?.let { xOf(it.x) } ?: xOf(x)
                drawLine(Hue.dim, Offset(cx, 0f), Offset(cx, plotH), strokeWidth = 1.dp.toPx())
                for (s in series) {
                    val p = nearest(s, x) ?: continue
                    val o = Offset(xOf(p.x), yOf(p.value!!))
                    drawCircle(Hue.card, 6.dp.toPx(), o)
                    drawCircle(s.color, 4.dp.toPx(), o)
                }
            }
        }
    }
}

/** 区間の長さを「1分ごと」「1.5分ごと」のように */
fun bucketLabel(sec: Long): String {
    val m = sec / 60.0
    val s = if (m == ceil(m)) String.format(Locale.US, "%.0f", m) else String.format(Locale.US, "%.1f", m)
    return tr("averaged over $s-min steps", "$s 分ごとの平均")
}
