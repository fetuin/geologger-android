package com.usepocket.geologger.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.usepocket.geologger.data.Walk
import com.usepocket.geologger.geo.Geo
import com.usepocket.geologger.i18n.I18n
import com.usepocket.geologger.i18n.tr
import com.usepocket.geologger.walk.WalkDay
import com.usepocket.geologger.walk.WalkDays
import com.usepocket.geologger.walk.WalkFormat
import com.usepocket.geologger.walk.WalkRules
import com.usepocket.geologger.walk.WalkCriteria
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun hm(sec: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(sec * 1000))

internal fun dayLabel(dayStartSec: Long, todayStartSec: Long = WalkDays.dayStart(System.currentTimeMillis() / 1000)): String =
    when (dayStartSec) {
        todayStartSec -> tr("Today", "今日")
        todayStartSec - 86400 -> tr("Yesterday", "昨日")
        else -> SimpleDateFormat(if (I18n.ja) "M/d（E）" else "EEE MM/dd", I18n.locale)
            .format(Date(dayStartSec * 1000))
    }

/** その日の何回目か。「1st walk」「1回目」 */
internal fun ordinal(n: Int): String {
    if (I18n.ja) return "${n}回目"
    val suffix = if (n % 100 in 11..13) "th" else when (n % 10) {
        1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th"
    }
    return "$n$suffix walk"
}

/** walkStatus のうち「歩行の途中」にあたるもの */
internal fun walkActive(status: String) = status == "walking" || status == "paused" || status == "manual"

/**
 * 歩行アクティビティーの一覧。日ごとに「何回歩いたか」と、1回ずつの距離・時間・速度・歩数。
 * 行をタップすると詳細（歩幅・推移グラフ・削除）。サーバーへは送らない、この端末の中だけの記録。
 */
@Composable
fun WalksScreen(
    walks: List<Walk>,
    /** LocationService.walkStatus */
    walkStatus: String,
    tracking: Boolean,
    walkDetect: Boolean,
    days: Int,
    onAllow: () -> Unit,
    onStartRecording: () -> Unit,
    onWalkStart: () -> Unit,
    onWalkStop: () -> Unit,
    onOpen: (Long) -> Unit,
    /** 基準（WalkQuality）に合わない、1.3 までに残った自動の歩行の数 */
    unfitCount: Int = 0,
    onRemoveUnfit: () -> Unit = {},
    criteria: WalkCriteria = WalkCriteria.DEFAULT,
    /** 推移を比べられる歩行があるか */
    canCompare: Boolean = false,
    onCompare: () -> Unit = {},
    /** 直近3時間の1分ごとの歩数（1.8〜） */
    stepBins: List<com.usepocket.geologger.walk.StepBin> = emptyList(),
) {
    val grouped = WalkDays.group(walks)
    var confirmUnfit by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
        item {
            StatusCard(walkStatus, tracking, walkDetect, onAllow, onStartRecording, onWalkStart, onWalkStop)
        }

        item { Card { StepsChart(stepBins) } }

        if (canCompare) {
            item {
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                    PrimaryButton(
                        tr("Compare recent walks ›", "最近の歩行を比べる ›"), Modifier.weight(1f), plain = true,
                        onClick = onCompare
                    )
                }
            }
        }

        if (unfitCount > 0) {
            item {
                Card {
                    Text(
                        tr("$unfitCount walk" + (if (unfitCount == 1) "" else "s") + " that don't look like walking",
                            "歩行らしくない記録が $unfitCount 件あります"),
                        color = Hue.text, fontSize = 15.sp, fontWeight = FontWeight.Bold
                    )
                    Note(qualityText(criteria) + tr(
                        " These were kept by an earlier version or under looser criteria. Walks you started or " +
                            "ended by hand are not counted.",
                        "以前の版や、ゆるい条件のときに残ったものです。手動で始めた・終えた歩行は数えていません。"
                    ))
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        PrimaryButton(
                            tr("Remove them", "まとめて削除"), Modifier.weight(1f), danger = true,
                            onClick = { confirmUnfit = true }
                        )
                    }
                }
            }
        }

        if (grouped.isEmpty()) {
            item {
                Card {
                    Body(
                        tr(
                            "No walks yet. A detected walk is kept when it meets the walk criteria in " +
                                "Settings (by default at least 500 m and 5 minutes at a walking or running pace). " +
                                "A walk you start with “Start walk” is always kept.",
                            "まだ歩行の記録はありません。自動で見つけた歩行は、設定の「歩行として残す条件」を満たすと" +
                                "残ります（既定は 500 m 以上・5 分以上で、歩き・走りらしい速さ）。「歩行を開始」で始めた歩行は必ず残ります。"
                        )
                    )
                }
            }
        }

        grouped.forEach { day ->
            item(key = "d${day.dayStartSec}") { DayHeader(day, dayLabel(day.dayStartSec)) }
            items(day.walks, key = { "w${it.id}" }) { w ->
                WalkRow(day.walks.indexOf(w) + 1, w, onClick = { onOpen(w.id) })
                HorizontalDivider(color = Color(0xFF1F2328))
            }
        }

        item {
            Note(
                tr(
                    "Showing the last $days days. Tap a walk for its stride, charts, or to delete it. " +
                        "Automatically detected walks are only kept when they look like walking or running. " +
                        qualityText(criteria) + " " +
                        "Walks stay on this phone and are never uploaded; the points sent to the server " +
                        "are the same as without walk detection. A “~” distance means GPS was unavailable " +
                        "(indoors, underground) and it was estimated from your steps.",
                    "直近 $days 日分を表示しています。行をタップすると歩幅・グラフの表示や削除ができます。" +
                        "自動で見つけた歩行は、歩き・走りらしいものだけを残します。" + qualityText(criteria) +
                        "歩行の記録はこの端末の中だけにあり、サーバーへは送りません（サーバーへ送る点は、" +
                        "歩行の検知が無いときと同じです）。距離の「~」は GPS が取れず（屋内・地下など）、" +
                        "歩数から見積もったことを表します。"
                )
            )
        }
    }

    if (confirmUnfit) {
        AlertDialog(
            onDismissRequest = { confirmUnfit = false },
            title = { Text(tr("Remove $unfitCount walks?", "$unfitCount 件を削除しますか？")) },
            text = {
                Text(tr(
                    "Automatically detected walks that don't meet the criteria above will be deleted. " +
                        "Stored location points are not touched. This cannot be undone.",
                    "上の基準に合わない、自動で見つけた歩行の記録を削除します。記録した位置の点は残ります。元に戻せません。"
                ))
            },
            confirmButton = {
                TextButton(onClick = { confirmUnfit = false; onRemoveUnfit() }) {
                    Text(tr("Delete", "削除"), color = Hue.bad)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnfit = false }) { Text(tr("Cancel", "キャンセル")) }
            },
            containerColor = Hue.card,
            titleContentColor = Hue.text,
            textContentColor = Hue.dim,
        )
    }
}

/** 残す条件の説明（設定の値から。オフの条件は書かない） */
internal fun qualityText(c: WalkCriteria): String {
    val en = ArrayList<String>(); val ja = ArrayList<String>()
    if (c.minDistanceM > 0) { en += "under ${Geo.formatDistance(c.minDistanceM.toDouble())}"; ja += "距離 ${Geo.formatDistance(c.minDistanceM.toDouble())} 未満" }
    if (c.minDurationMin > 0) { en += "shorter than ${c.minDurationMin} min"; ja += "${c.minDurationMin} 分未満" }
    if (c.minSpeedKmh > 0) { en += "an average speed under ${c.minSpeedKmh} km/h"; ja += "平均速度 ${c.minSpeedKmh} km/h 未満" }
    if (c.maxSpeedKmh > 0) { en += "over ${c.maxSpeedKmh} km/h"; ja += "${c.maxSpeedKmh} km/h 超" }
    if (c.minStrideCm > 0) { en += "a stride under ${c.minStrideCm} cm"; ja += "歩幅 ${c.minStrideCm} cm 未満" }
    if (c.maxStrideCm > 0) { en += "a stride over ${c.maxStrideCm / 100.0} m"; ja += "歩幅 ${c.maxStrideCm / 100.0} m 超" }
    if (c.minCadence > 0) { en += "fewer than ${c.minCadence} steps a minute"; ja += "1分の歩数 ${c.minCadence} 歩未満" }
    if (en.isEmpty()) return tr("No criteria are set (Settings → Walk criteria).", "条件はすべてオフです（設定 → 歩行として残す条件）。")
    return tr(
        "Left out: " + en.joinToString(", ") + " (time spent standing still is not counted for speed and cadence; " +
            "change these in Settings → Walk criteria).",
        "除外するのは、" + ja.joinToString("・") + " のものです（速度とピッチは立ち止まっていた時間を除いて測ります。" +
            "設定 →「歩行として残す条件」で変えられます）。"
    )
}

@Composable
private fun StatusCard(
    walkStatus: String,
    tracking: Boolean,
    walkDetect: Boolean,
    onAllow: () -> Unit,
    onStartRecording: () -> Unit,
    onWalkStart: () -> Unit,
    onWalkStop: () -> Unit,
) {
    val active = tracking && walkActive(walkStatus)
    val needPerm = tracking && walkStatus == "no-permission"
    Card(
        fill = if (active) Hue.goodBg else if (needPerm) Hue.badBg else Hue.card,
        edge = if (active) Hue.goodEdge else if (needPerm) Hue.badEdge else Hue.cardEdge,
    ) {
        val fast = WalkRules.FAST_INTERVAL_MS / 1000
        val (title, body) = when {
            !tracking -> tr("Not recording", "記録していません") to
                tr("Walks are detected and recorded while recording is on.", "歩行の検知と記録は、位置の記録中に行います。")
            walkStatus == "manual" -> tr("Walk in progress", "歩行中（手動）") to
                tr(
                    "Started by hand: it keeps going, with a fix every $fast s, until you tap “End walk”.",
                    "手動で始めた歩行です。「歩行を終了」を押すまで、$fast 秒ごとに測位して続きます。"
                )
            walkStatus == "walking" -> tr("Walking now", "歩行中") to
                tr("A fix is taken every $fast s to measure the walk.", "歩行を測るため、$fast 秒ごとに測位しています。")
            walkStatus == "paused" -> tr("Walk paused", "歩行を一時停止中") to
                tr(
                    "You have stopped. If you walk on within " +
                        "${(WalkRules.END_AFTER_MS - WalkRules.PAUSE_AFTER_MS) / 60000} minutes it counts as the " +
                        "same walk. Fixes are back to the normal interval.",
                    "立ち止まっています。${(WalkRules.END_AFTER_MS - WalkRules.PAUSE_AFTER_MS) / 60000} 分以内に" +
                        "歩き出せば同じ1回として続きます。測位は元の間隔に戻っています。"
                )
            !walkDetect -> tr("Automatic detection is off", "自動の検知はオフです") to
                tr(
                    "Turn on “Detect walks” in Settings to find walks by themselves, or start one by hand.",
                    "設定の「歩行を検知する」をオンにすると自動で見つけます。手動で始めることもできます。"
                )
            walkStatus == "no-permission" -> tr("Permission needed", "権限が必要です") to
                tr(
                    "Allow “Physical activity” so the app can read the step sensor. Without it walks are " +
                        "not detected and no steps are counted; location recording keeps working.",
                    "歩数センサーを読むために「身体活動」を許可してください。許可しないと歩行の自動検知と" +
                        "歩数の記録ができません（位置の記録はそのまま動きます）。"
                )
            walkStatus == "no-sensor" -> tr("No step sensor", "歩数センサーがありません") to
                tr(
                    "This phone has no step sensor, so walks are not detected. You can still start one by hand.",
                    "この端末には歩数センサーが無いため、自動では検知できません。手動で始めることはできます。"
                )
            walkStatus == "idle" -> tr("Waiting for a walk", "歩行を待っています") to
                tr(
                    "After about ${WalkRules.START_STEPS} steps in a row, fixes speed up to every $fast s " +
                        "until you stop. You can also start a walk by hand.",
                    "${WalkRules.START_STEPS} 歩ほど続けて歩くと、止まるまで $fast 秒ごとの測位になります。" +
                        "手動で始めることもできます。"
                )
            else -> tr("Starting…", "準備中…") to tr("The step sensor is being switched on.", "歩数センサーを準備しています。")
        }
        Text(title, color = Hue.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Note(body)

        Row(
            Modifier.fillMaxWidth().padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when {
                !tracking -> PrimaryButton(tr("Start recording", "記録を開始"), Modifier.weight(1f), onClick = onStartRecording)
                active -> PrimaryButton(tr("End walk", "歩行を終了"), Modifier.weight(1f), danger = true, onClick = onWalkStop)
                else -> PrimaryButton(tr("Start walk", "歩行を開始"), Modifier.weight(1f), onClick = onWalkStart)
            }
            if (needPerm) {
                PrimaryButton(tr("Allow", "許可する"), Modifier.weight(1f), plain = true, onClick = onAllow)
            }
        }
    }
}

@Composable
private fun DayHeader(day: WalkDay, label: String) {
    val n = day.walks.size
    Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp)) {
        Text(label, color = Hue.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(
            tr("$n walk" + (if (n == 1) "" else "s"), "${n}回") +
                "  ·  " + Geo.formatDistance(day.totalMeters) +
                "  ·  " + WalkFormat.duration(day.totalMs) +
                "  ·  " + tr("%,d steps".format(day.totalSteps), "%,d 歩".format(day.totalSteps)),
            color = Hue.dim, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)
        )
    }
}

@Composable
private fun WalkRow(n: Int, w: Walk, onClick: () -> Unit) {
    val (meters, estimated) = WalkFormat.distance(w.distM, w.fixes, w.steps)
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ordinal(n), color = Hue.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(
                "  ${hm(w.startT)} – " + if (w.done) hm(w.endT) else tr("now", "現在"),
                color = Hue.faint, fontSize = 12.sp, modifier = Modifier.weight(1f)
            )
            if (w.manual) Text(tr("manual  ", "手動  "), color = Hue.faint, fontSize = 11.sp)
            if (!w.done) Text(tr("in progress", "記録中"), color = Hue.good, fontSize = 11.sp)
            Text("  ›", color = Hue.faint, fontSize = 16.sp)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Figure((if (estimated) "~" else "") + Geo.formatDistance(meters), tr("distance", "距離"))
            Figure(WalkFormat.duration(w.durationMs), tr("time", "時間"))
            Figure(WalkFormat.speed(meters, w.durationMs), tr("avg speed", "平均速度"))
            Figure("%,d".format(w.steps), tr("steps", "歩数"))
        }
    }
}

@Composable
internal fun Figure(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(value, color = Hue.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Hue.faint, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
    }
}
