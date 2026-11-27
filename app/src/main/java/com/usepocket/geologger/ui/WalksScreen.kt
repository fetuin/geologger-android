package com.usepocket.geologger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.usepocket.geologger.data.Walk
import com.usepocket.geologger.geo.Geo
import com.usepocket.geologger.walk.WalkDay
import com.usepocket.geologger.walk.WalkDays
import com.usepocket.geologger.walk.WalkFormat
import com.usepocket.geologger.walk.WalkRules
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun hm(sec: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(sec * 1000))

private fun dayLabel(dayStartSec: Long, todayStartSec: Long): String = when (dayStartSec) {
    todayStartSec -> "Today"
    todayStartSec - 86400 -> "Yesterday"
    else -> SimpleDateFormat("EEE MM/dd", Locale.US).format(Date(dayStartSec * 1000))
}

private fun ordinal(n: Int): String {
    val suffix = if (n % 100 in 11..13) "th" else when (n % 10) {
        1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th"
    }
    return "$n$suffix walk"
}

/**
 * 歩行アクティビティーの一覧。日ごとに「何回歩いたか」と、1回ずつの距離・時間・速度・歩数。
 * サーバーへは送らない、この端末の中だけの記録。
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
) {
    val grouped = WalkDays.group(walks)
    val todayStart = WalkDays.dayStart(System.currentTimeMillis() / 1000)

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
        item { StatusCard(walkStatus, tracking, walkDetect, onAllow, onStartRecording) }

        if (grouped.isEmpty()) {
            item {
                Card {
                    Body(
                        "No walks yet. A walk is kept once you have walked for at least " +
                            "${WalkRules.KEEP_MIN_DURATION_MS / 60000} minutes " +
                            "(${WalkRules.KEEP_MIN_STEPS} steps or more)."
                    )
                }
            }
        }

        grouped.forEach { day ->
            item(key = "d${day.dayStartSec}") { DayHeader(day, dayLabel(day.dayStartSec, todayStart)) }
            items(day.walks, key = { "w${it.id}" }) { w ->
                WalkRow(day.walks.indexOf(w) + 1, w)
                HorizontalDivider(color = Color(0xFF1F2328))
            }
        }

        item {
            Note(
                "Showing the last $days days. Walks stay on this phone and are never uploaded; the " +
                    "points sent to the server are the same as without walk detection. Distance comes " +
                    "from the GPS fixes taken while walking; a “~” means GPS was unavailable (indoors, " +
                    "underground) and the distance was estimated from your steps."
            )
        }
    }
}

@Composable
private fun StatusCard(
    walkStatus: String,
    tracking: Boolean,
    walkDetect: Boolean,
    onAllow: () -> Unit,
    onStartRecording: () -> Unit,
) {
    val active = walkStatus == "walking"
    Card(
        fill = if (active) Hue.goodBg else if (walkStatus == "no-permission") Hue.badBg else Hue.card,
        edge = if (active) Hue.goodEdge else if (walkStatus == "no-permission") Hue.badEdge else Hue.cardEdge,
    ) {
        val (title, body) = when {
            !walkDetect -> "Walk detection is off" to
                "Turn on “Detect walks” in Settings to record walks."
            !tracking -> "Not recording" to
                "Walks are detected while recording is on."
            walkStatus == "no-permission" -> "Permission needed" to
                "Allow “Physical activity” so the app can read the step sensor. Location " +
                "recording keeps working without it."
            walkStatus == "no-sensor" -> "No step sensor" to
                "This phone has no step sensor, so walks cannot be detected."
            walkStatus == "walking" -> "Walking now" to
                "A fix is taken every ${WalkRules.FAST_INTERVAL_MS / 1000} s to measure the walk."
            walkStatus == "paused" -> "Walk paused" to
                "You have stopped. If you walk on within " +
                "${(WalkRules.END_AFTER_MS - WalkRules.PAUSE_AFTER_MS) / 60000} minutes it counts as the " +
                "same walk. Fixes are back to the normal interval."
            walkStatus == "idle" -> "Waiting for a walk" to
                "After about ${WalkRules.START_STEPS} steps in a row, fixes speed up to every " +
                "${WalkRules.FAST_INTERVAL_MS / 1000} s until you stop."
            else -> "Starting…" to "The step sensor is being switched on."
        }
        Text(title, color = Hue.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Note(body)
        if (walkDetect && !tracking) {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                PrimaryButton("Start recording", Modifier.weight(1f), onClick = onStartRecording)
            }
        } else if (walkStatus == "no-permission") {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                PrimaryButton("Allow", Modifier.weight(1f), onClick = onAllow)
            }
        }
    }
}

@Composable
private fun DayHeader(day: WalkDay, label: String) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp)) {
        Text(label, color = Hue.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(
            "${day.walks.size} walk" + (if (day.walks.size == 1) "" else "s") +
                "  ·  " + Geo.formatDistance(day.totalMeters) +
                "  ·  " + WalkFormat.duration(day.totalMs) +
                "  ·  " + "%,d steps".format(day.totalSteps),
            color = Hue.dim, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)
        )
    }
}

@Composable
private fun WalkRow(n: Int, w: Walk) {
    val (meters, estimated) = WalkFormat.distance(w.distM, w.fixes, w.steps)
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ordinal(n), color = Hue.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(
                "  ${hm(w.startT)} – " + if (w.done) hm(w.endT) else "now",
                color = Hue.faint, fontSize = 12.sp, modifier = Modifier.weight(1f)
            )
            if (!w.done) Text("in progress", color = Hue.good, fontSize = 11.sp)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Figure((if (estimated) "~" else "") + Geo.formatDistance(meters), "distance")
            Figure(WalkFormat.duration(w.durationMs), "time")
            Figure(WalkFormat.speed(meters, w.durationMs), "avg speed")
            Figure("%,d".format(w.steps), "steps")
        }
    }
}

@Composable
private fun Figure(value: String, label: String) {
    Column {
        Text(value, color = Hue.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Hue.faint, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
    }
}
