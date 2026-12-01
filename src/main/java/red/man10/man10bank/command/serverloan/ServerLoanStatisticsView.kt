package red.man10.man10bank.command.serverloan

import red.man10.man10bank.api.model.response.ServerLoanStatistics
import red.man10.man10bank.util.BalanceFormats
import java.util.Locale

/**
 * 新しいリボ全体の統計（/bankop serverloan stats）を、チャット表示用の行にする。
 *
 * 元金と利息をそれぞれ「増えた額 → 返された額（支払率）」の順に並べ、最後に今の残りを出す。
 * チャットを開かなくても全体が見えるよう、10行以内に収める。
 */
object ServerLoanStatisticsView {

    fun lines(stats: ServerLoanStatistics): List<String> {
        val lines = mutableListOf(
            "§e§n == リボの統計（新リボ・累計） ==",
            "§b借入元金: ${BalanceFormats.coloredYen(stats.borrowedPrincipal)}",
            "§b返済元金: ${BalanceFormats.coloredYen(stats.repaidPrincipal)}${rate(stats.principalRepaymentRate)}",
            "§b発生利息: ${BalanceFormats.coloredYen(stats.accruedInterest)}",
            "§b支払利息: ${BalanceFormats.coloredYen(stats.paidInterest)}${rate(stats.interestPaymentRate)}",
            "§b未返済の元金: ${BalanceFormats.coloredYen(stats.outstandingPrincipal)}",
            "§b未払いの利息: ${BalanceFormats.coloredYen(stats.outstandingInterest)}",
            "§b残債があるリボ: §f${stats.activeContracts}件",
        )
        // 運営が残債を調整した分は、借入にも返済にも数えていない。上の数字が合わない理由になるので、あるときだけ出す。
        if (stats.adjustedPrincipal != 0.0 || stats.adjustedInterest != 0.0) {
            lines += "§7運営の調整: 元金 ${signed(stats.adjustedPrincipal)}円 / 利息 ${signed(stats.adjustedInterest)}円"
        }
        return lines
    }

    /** 支払率の表記（0.1234 → "（支払率 12.3%）"）。借入や利息がまだ無く、率を出せないときは何も出さない。 */
    private fun rate(rate: Double?): String {
        if (rate == null) return ""
        return " §7（支払率 ${String.format(Locale.ROOT, "%.1f", rate * 100)}%）"
    }

    /** 増減の表記（増は "+5,000"、減は "-300"、変化なしは "0"）。 */
    private fun signed(value: Double): String {
        val text = BalanceFormats.amount(value)
        return if (value > 0.0) "+$text" else text
    }
}
