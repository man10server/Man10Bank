package red.man10.man10bank.util

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * 日利の表示と入力。銀行サーバーは日利を小数（0.02 = 2%）で持つが、画面とコマンドでは % で扱う。
 */
object RateFormats {

    /** 小数の日利を % 表記にする（0.02 → "2%"、0.001 → "0.1%"）。% の小数は4桁までで、末尾の 0 は出さない。 */
    fun percent(rate: Double): String {
        val percent = BigDecimal.valueOf(rate).movePointRight(2).setScale(PERCENT_DECIMALS, RoundingMode.HALF_UP)
        return percent.stripTrailingZeros().toPlainString() + "%"
    }

    /**
     * % 表記の入力を小数の日利にする（"2%" → 0.02）。
     * 0.02 と 2 の取り違えを防ぐため、末尾の % を必須にする。% が無い、数値でない、0%〜100% の範囲外なら null。
     */
    fun parsePercent(text: String): Double? {
        if (!text.endsWith("%")) return null
        val percent = text.dropLast(1).toBigDecimalOrNull() ?: return null
        if (percent < BigDecimal.ZERO || percent > BigDecimal(100)) return null
        return percent.movePointLeft(2).toDouble()
    }

    private const val PERCENT_DECIMALS = 4
}
