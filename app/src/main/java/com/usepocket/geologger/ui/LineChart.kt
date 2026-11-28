package com.usepocket.geologger.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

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

/**
 * 1本だけの折れ線グラフ（凡例なし。題名が系列名を兼ねる）。
 * 縦軸は 0 から。値の無い点（null）で線を切る。指で触れた・なぞった位置の値を上に出す。
 */
@Composable
fun LineChart(
    title: String,
    points: List<SeriesPoint>,
    format: (Double) -> String,
    modifier: Modifier = Modifier,
    color: Color = Hue.pick,
) {
    val values = points.mapNotNull { it.value }
    var picked by remember(points) { mutableStateOf<Int?>(null) }
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = Hue.faint, fontSize = 10.sp)

    val xMax = (points.maxOfOrNull { it.minute } ?: 1.0).coerceAtLeast(1.0)
    val yTop = niceMax((values.maxOrNull() ?: 0.0) * 1.1)
    val avg = if (values.isEmpty()) null else values.average()

    val readout = picked?.let { i ->
        val p = points[i]
        String.format(java.util.Locale.US, "%.0f", p.minute) + tr(" min", " 分") + "  ·  " +
            (p.value?.let(format) ?: "--")
    } ?: avg?.let { tr("average ", "平均 ") + format(it) } ?: ""

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(title, color = Hue.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(readout, color = if (picked != null) Hue.text else Hue.dim, fontSize = 12.sp)
        }

        if (values.isEmpty()) {
            Note(tr("Not enough data for this chart.", "このグラフに使えるデータがありません。"))
            return@Column
        }

        val desc = tr(
            "$title. Lowest ${format(values.min())}, highest ${format(values.max())}, average ${format(avg!!)}.",
            "$title。最低 ${format(values.min())}、最高 ${format(values.max())}、平均 ${format(avg!!)}。"
        )

        Canvas(
            Modifier
                .fillMaxWidth()
                .height(150.dp)
                .padding(top = 8.dp)
                .semantics { contentDescription = desc }
                .pointerInput(points) {
                    val left = 40.dp.toPx()
                    fun pick(x: Float) {
                        val w = size.width - left
                        if (w <= 0) return
                        val minute = ((x - left) / w).coerceIn(0f, 1f) * xMax
                        picked = points.indices
                            .filter { points[it].value != null }
                            .minByOrNull { abs(points[it].minute - minute) }
                    }
                    detectTapGestures { pick(it.x) }
                }
                .pointerInput(points) {
                    val left = 40.dp.toPx()
                    detectHorizontalDragGestures { change, _ ->
                        val w = size.width - left
                        if (w > 0) {
                            val minute = ((change.position.x - left) / w).coerceIn(0f, 1f) * xMax
                            picked = points.indices
                                .filter { points[it].value != null }
                                .minByOrNull { abs(points[it].minute - minute) }
                        }
                    }
                }
        ) {
            val left = 40.dp.toPx()
            val bottom = 18.dp.toPx()
            val plotW = size.width - left
            val plotH = size.height - bottom
            fun xOf(m: Double) = left + (m / xMax * plotW).toFloat()
            fun yOf(v: Double) = (plotH - v / yTop * plotH).toFloat()

            // 目盛り線は控えめに（0・半分・上限の3本）
            for (f in listOf(0.0, 0.5, 1.0)) {
                val y = yOf(yTop * f)
                drawLine(Hue.cardEdge, Offset(left, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                val t = measurer.measure(format(yTop * f), labelStyle)
                drawText(t, topLeft = Offset(left - t.size.width - 6.dp.toPx(), y - t.size.height / 2f))
            }
            // 横軸は 0・真ん中・終わりの分
            for (m in listOf(0.0, xMax / 2, xMax)) {
                val t = measurer.measure(String.format(java.util.Locale.US, "%.0f", m) + tr(" min", " 分"), labelStyle)
                val x = (xOf(m) - t.size.width / 2f).coerceIn(left, size.width - t.size.width)
                drawText(t, topLeft = Offset(x, plotH + 3.dp.toPx()))
            }

            // 線。値の無い点で切る。前後がつながらない1点は小さな点で出す
            val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            var path = Path()
            var run = 0
            fun flush(lastIndex: Int) {
                if (run == 1) {
                    val p = points[lastIndex]
                    drawCircle(color, 3.dp.toPx(), Offset(xOf(p.minute), yOf(p.value!!)))
                } else if (run > 1) {
                    drawPath(path, color, style = stroke)
                }
                path = Path(); run = 0
            }
            points.forEachIndexed { i, p ->
                val v = p.value
                if (v == null) {
                    flush(i - 1)
                } else {
                    val o = Offset(xOf(p.minute), yOf(v))
                    if (run == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
                    run++
                }
            }
            flush(points.lastIndex)

            // 触れている点
            picked?.let { i ->
                val p = points[i]
                val v = p.value ?: return@let
                val x = xOf(p.minute)
                drawLine(Hue.dim, Offset(x, 0f), Offset(x, plotH), strokeWidth = 1.dp.toPx())
                drawCircle(Hue.card, 6.dp.toPx(), Offset(x, yOf(v)))
                drawCircle(color, 4.dp.toPx(), Offset(x, yOf(v)))
            }
        }
    }
}

/** 区間の長さを「1分ごと」「1.5分ごと」のように */
fun bucketLabel(sec: Long): String {
    val m = sec / 60.0
    val s = if (m == ceil(m)) String.format(java.util.Locale.US, "%.0f", m) else String.format(java.util.Locale.US, "%.1f", m)
    return tr("averaged over $s-min steps", "$s 分ごとの平均")
}
