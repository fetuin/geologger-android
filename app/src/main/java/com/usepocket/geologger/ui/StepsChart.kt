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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import com.usepocket.geologger.walk.StepBin
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

private fun clock(sec: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(sec * 1000))

/** 縦軸の上限を 10・20・50・100・… のきりの良い値に */
private fun niceSteps(v: Int): Int {
    if (v <= 10) return 10
    val p = Math.pow(10.0, Math.floor(Math.log10(v.toDouble()))).toInt()
    return listOf(1, 2, 5, 10).map { it * p }.first { it >= v }
}

/**
 * 直近の歩数の棒グラフ（1.8〜）。1本 = 1分。横軸は5分おきに目盛り、30分おきに時刻。
 * 計測していなかった時間（記録停止中・歩行の検知オフ）は灰色の帯にして、歩数 0 と区別する。
 * 触れた・なぞった位置の分の歩数を上に出す。
 */
@Composable
fun StepsChart(bins: List<StepBin>, modifier: Modifier = Modifier) {
    var picked by remember(bins) { mutableStateOf<Int?>(null) }
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = Hue.faint, fontSize = 10.sp)
    val total = bins.sumOf { it.steps }
    val top = niceSteps(bins.maxOfOrNull { it.steps } ?: 0)
    val monitored = bins.count { it.coverage >= 0.5 }

    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(tr("Steps, last 3 hours", "歩数（直近3時間）"), color = Hue.text, fontSize = 14.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            val head = picked?.let { i ->
                val b = bins[i]
                clock(b.startSec) + "  ·  " +
                    if (b.coverage < 0.5 && b.steps == 0) tr("not measured", "未計測")
                    else tr("%,d steps".format(b.steps), "%,d 歩".format(b.steps))
            } ?: tr("total %,d".format(total), "合計 %,d 歩".format(total))
            Text(head, color = if (picked != null) Hue.text else Hue.dim, fontSize = 12.sp)
        }

        if (bins.isEmpty()) {
            Note(tr("No step data yet.", "まだ歩数の記録がありません。"))
            return@Column
        }

        val desc = tr(
            "Steps per minute over the last 3 hours, total $total. Measured for $monitored of ${bins.size} minutes.",
            "直近3時間の1分ごとの歩数。合計 $total 歩。${bins.size} 分のうち $monitored 分を計測。"
        )

        Canvas(
            Modifier
                .fillMaxWidth()
                .height(140.dp)
                .padding(top = 8.dp)
                .semantics { contentDescription = desc }
                .pointerInput(bins) {
                    val left = 36.dp.toPx()
                    detectTapGestures {
                        val w = size.width - left
                        if (w > 0) picked = (((it.x - left) / w) * bins.size).toInt().coerceIn(0, bins.lastIndex)
                    }
                }
                .pointerInput(bins) {
                    val left = 36.dp.toPx()
                    detectHorizontalDragGestures { change, _ ->
                        val w = size.width - left
                        if (w > 0) picked = (((change.position.x - left) / w) * bins.size).toInt().coerceIn(0, bins.lastIndex)
                    }
                }
        ) {
            val left = 36.dp.toPx()
            val bottom = 20.dp.toPx()
            val plotW = size.width - left
            val plotH = size.height - bottom
            val slot = plotW / bins.size
            fun yOf(v: Int) = plotH - v.toFloat() / top * plotH

            // 計測していなかった分は灰色の帯
            bins.forEachIndexed { i, b ->
                if (b.coverage < 0.5 && b.steps == 0) {
                    drawRect(Hue.cardEdge.copy(alpha = 0.55f), Offset(left + i * slot, 0f), Size(ceil(slot), plotH))
                }
            }
            // 目盛り線（0・半分・上限）
            for (f in listOf(0.0, 0.5, 1.0)) {
                val v = (top * f).toInt()
                val y = yOf(v)
                drawLine(Hue.cardEdge, Offset(left, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                val t = measurer.measure("%,d".format(v), labelStyle)
                drawText(t, topLeft = Offset(left - t.size.width - 6.dp.toPx(), y - t.size.height / 2f))
            }
            // 棒。1分が細いので、隙間は取れるときだけ取る
            val gap = if (slot >= 3.dp.toPx()) 1.dp.toPx() else 0f
            val r = minOf(2.dp.toPx(), (slot - gap) / 2)
            bins.forEachIndexed { i, b ->
                if (b.steps <= 0) return@forEachIndexed
                val x = left + i * slot + gap / 2
                val y = yOf(b.steps)
                drawRoundRect(
                    color = if (picked == i) Hue.text else Hue.pick,
                    topLeft = Offset(x, y),
                    size = Size((slot - gap).coerceAtLeast(1f), plotH - y),
                    cornerRadius = CornerRadius(r, r)
                )
            }
            // 横軸: 5分おきに目盛り、30分おきに時刻
            val axisY = plotH
            drawLine(Hue.dim, Offset(left, axisY), Offset(size.width, axisY), strokeWidth = 1.dp.toPx())
            bins.forEachIndexed { i, b ->
                val minute = (b.startSec / 60) % 60
                if (minute % 5L != 0L) return@forEachIndexed
                val x = left + i * slot
                val major = minute % 30L == 0L
                val len = if (major) 6.dp.toPx() else 3.dp.toPx()
                drawLine(if (major) Hue.dim else Hue.faint, Offset(x, axisY), Offset(x, axisY + len), strokeWidth = 1.dp.toPx())
                if (major) {
                    val t = measurer.measure(clock(b.startSec), labelStyle)
                    val tx = (x - t.size.width / 2f).coerceIn(left, size.width - t.size.width)
                    drawText(t, topLeft = Offset(tx, axisY + 7.dp.toPx()))
                }
            }
            // 触れている分
            picked?.let { i ->
                val x = left + i * slot + slot / 2
                drawLine(Hue.dim, Offset(x, 0f), Offset(x, plotH), strokeWidth = 1.dp.toPx())
            }
        }
        Note(
            tr(
                "One bar per minute. Gray stretches were not measured (recording stopped, or walk detection off). " +
                    "Steps are saved every minute, so the last minute may not show yet.",
                "1本が1分です。灰色の帯は計測していなかった時間です（記録の停止中や、歩行の検知がオフのとき）。" +
                    "歩数は1分おきに保存するので、直前の1分はまだ出ないことがあります。"
            )
        )
    }
}
