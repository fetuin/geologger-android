package com.usepocket.geologger.walk

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * 端末の歩数センサーから歩数を受け取る。
 *
 * Google Play 開発者サービスの Activity Recognition は使わず、端末の歩数検出センサー
 * （TYPE_STEP_DETECTOR、無ければ TYPE_STEP_COUNTER）を直接読む。位置情報と同じく
 * GMS への依存を増やさないため。
 *
 * - 画面が消えていても届くよう、あれば「wake-up」版のセンサーを使う
 * - 最大10秒まとめて届けてよいことにして、CPU を起こす回数を減らす
 * - 届いた歩数はイベントの発生時刻（壁時計に直したもの）付きで渡す
 */
class StepSource(
    private val context: Context,
    private val onSteps: (tMs: Long, n: Int) -> Unit,
) : SensorEventListener {

    enum class Status { OFF, NO_PERMISSION, NO_SENSOR, LISTENING }

    companion object {
        private const val TAG = "GeoLogger/Steps"
        private const val MAX_LATENCY_US = 10_000_000

        /** Android 10 以降は「身体活動」の権限が要る。それ未満は不要 */
        fun hasPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
                PackageManager.PERMISSION_GRANTED

        fun hasSensor(context: Context): Boolean {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            return sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null ||
                sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null
        }
    }

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var sensor: Sensor? = null
    private var lastCounter = -1f

    var status: Status = Status.OFF
        private set

    fun start(): Status {
        if (sensor != null) return status
        if (!hasPermission(context)) {
            status = Status.NO_PERMISSION
            return status
        }
        val s = pick(Sensor.TYPE_STEP_DETECTOR) ?: pick(Sensor.TYPE_STEP_COUNTER)
        if (s == null) {
            status = Status.NO_SENSOR
            return status
        }
        lastCounter = -1f
        val ok = sm.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL, MAX_LATENCY_US)
        if (!ok) {
            status = Status.NO_SENSOR
            return status
        }
        sensor = s
        status = Status.LISTENING
        Log.i(TAG, "歩数センサー開始 ${s.name} type=${s.type} wakeUp=${s.isWakeUpSensor}")
        return status
    }

    fun stop() {
        if (sensor != null) {
            sm.unregisterListener(this)
            sensor = null
        }
        status = Status.OFF
    }

    private fun pick(type: Int): Sensor? =
        sm.getDefaultSensor(type, true) ?: sm.getDefaultSensor(type)

    override fun onSensorChanged(e: SensorEvent) {
        val t = eventTimeMs(e.timestamp)
        when (e.sensor.type) {
            Sensor.TYPE_STEP_DETECTOR -> onSteps(t, 1)
            Sensor.TYPE_STEP_COUNTER -> {
                // 端末起動からの累計なので、差分だけを渡す。最初の1回は基準にするだけ
                val v = e.values[0]
                if (lastCounter >= 0f) {
                    val d = (v - lastCounter).toInt()
                    if (d in 1..10_000) onSteps(t, d)
                }
                lastCounter = v
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /**
     * センサーの時刻（起動からのナノ秒）を壁時計のミリ秒に直す。
     * まとめて届いた歩数も、実際に歩いた時刻で扱える。
     * 端末によって時刻の基準がずれていることがあるので、おかしな値なら受け取った時刻にする。
     */
    private fun eventTimeMs(timestampNs: Long): Long {
        val now = System.currentTimeMillis()
        val ageMs = (SystemClock.elapsedRealtimeNanos() - timestampNs) / 1_000_000
        return if (ageMs in 0..600_000) now - ageMs else now
    }
}
