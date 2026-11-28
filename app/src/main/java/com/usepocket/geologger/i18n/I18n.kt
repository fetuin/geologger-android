package com.usepocket.geologger.i18n

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * 表示言語（英語／日本語）の切り替え。
 *
 * 文言は呼ぶ場所で `tr("English", "日本語")` と両方書く。文言が数百もない小さなアプリなので、
 * strings.xml に分けるより、英語と日本語が並んで見えるほうが直しやすい。
 *
 * [mode] は Compose のスナップショット状態なので、画面から読めば切り替えた瞬間に描き直される
 * （Activity を作り直さなくてよい）。サービスの通知文も同じ関数で作る。
 */
object I18n {
    /** "auto"（端末の言語に合わせる）/ "en" / "ja" */
    var mode: String by mutableStateOf("auto")

    val ja: Boolean
        get() = when (mode) {
            "ja" -> true
            "en" -> false
            else -> Locale.getDefault().language == "ja"
        }

    /** 日付などの書式に使うロケール */
    val locale: Locale get() = if (ja) Locale.JAPAN else Locale.US

    fun normalize(m: String?): String = if (m == "en" || m == "ja") m else "auto"
}

fun tr(en: String, ja: String): String = if (I18n.ja) ja else en
