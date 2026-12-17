package com.example.durakoutline

import android.content.Context

/** Рамка карты в долях экрана (0..1). */
data class CardBox(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val suit: String = "",
    val label: String = "",
    /** Углы повёрнутой рамки (8 чисел, доли экрана), если известны. */
    val pts: FloatArray? = null
)

val SUIT_SYMBOLS = mapOf(
    "hearts" to "♥",
    "diamonds" to "♦",
    "clubs" to "♣",
    "spades" to "♠"
)

/** Настройки, общие для экрана настроек и сервиса захвата. */
class Config(ctx: Context) {
    private val p = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    var mode: String
        get() = p.getString("mode", "local") ?: "local"
        set(v) = p.edit().putString("mode", v).apply()

    var apiKey: String
        get() = p.getString("apiKey", "") ?: ""
        set(v) = p.edit().putString("apiKey", v).apply()

    var model: String
        get() = p.getString("model", "claude-sonnet-5-5") ?: "claude-sonnet-5-5"
        set(v) = p.edit().putString("model", v).apply()

    var colorIdx: Int
        get() = p.getInt("colorIdx", 0)
        set(v) = p.edit().putInt("colorIdx", v).apply()

    var lineWidth: Int
        get() = p.getInt("lineWidth", 4)
        set(v) = p.edit().putInt("lineWidth", v).apply()

    var dashed: Boolean
        get() = p.getBoolean("dashed", false)
        set(v) = p.edit().putBoolean("dashed", v).apply()

    var trump: String
        get() = p.getString("trump", "") ?: ""
        set(v) = p.edit().putString("trump", v).apply()

    var intervalSec: Int
        get() = p.getInt("intervalSec", 5)
        set(v) = p.edit().putInt("intervalSec", v).apply()

    var threshold: Int
        get() = p.getInt("threshold", 190)
        set(v) = p.edit().putInt("threshold", v).apply()

    var minSize: Int
        get() = p.getInt("minSize", 8)
        set(v) = p.edit().putInt("minSize", v).apply()

    val color: Int
        get() = COLORS[colorIdx.coerceIn(0, COLORS.size - 1)].second

    companion object {
        val COLORS = listOf(
            "Зелёный" to 0xFF00E676.toInt(),
            "Красный" to 0xFFFF1744.toInt(),
            "Жёлтый" to 0xFFFFEA00.toInt(),
            "Голубой" to 0xFF00B0FF.toInt(),
            "Белый" to 0xFFFFFFFF.toInt()
        )
    }
}
