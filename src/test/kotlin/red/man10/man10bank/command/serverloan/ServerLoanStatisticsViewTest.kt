package red.man10.man10bank.command.serverloan

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import red.man10.man10bank.api.model.response.ServerLoanStatistics

@DisplayName("ServerLoanStatisticsView のテスト")
class ServerLoanStatisticsViewTest {

    @Test
    @DisplayName("元金と利息を、増えた額・返された額（支払率）の順に並べ、最後に今の残りを出す")
    fun showsTotalsRatesAndOutstanding() {
        val stats = ServerLoanStatistics(
            borrowedPrincipal = 1_500_000.0,
            accruedInterest = 240_000.0,
            repaidPrincipal = 185_100.0,
            paidInterest = 60_000.0,
            principalRepaymentRate = 0.1234,
            interestPaymentRate = 0.25,
            outstandingPrincipal = 1_314_900.0,
            outstandingInterest = 180_000.0,
            activeContracts = 12,
        )

        assertEquals(
            listOf(
                "§e§n == リボの統計（新リボ・累計） ==",
                "§b借入元金: §e§l1,500,000円§r",
                "§b返済元金: §e§l185,100円§r §7（支払率 12.3%）",
                "§b発生利息: §e§l240,000円§r",
                "§b支払利息: §e§l60,000円§r §7（支払率 25.0%）",
                "§b未返済の元金: §e§l1,314,900円§r",
                "§b未払いの利息: §e§l180,000円§r",
                "§b残債があるリボ: §f12件",
            ),
            ServerLoanStatisticsView.lines(stats),
        )
    }

    @Test
    @DisplayName("借入も利息もまだ無いときは、支払率を出さない")
    fun omitsRatesWhenNothingToDivideBy() {
        val lines = ServerLoanStatisticsView.lines(ServerLoanStatistics())

        assertEquals("§b返済元金: §e§l0円§r", lines[2])
        assertEquals("§b支払利息: §e§l0円§r", lines[4])
        assertEquals(8, lines.size)
    }

    @Test
    @DisplayName("運営が残債を調整した分は、あるときだけ増減の符号を付けて出す")
    fun showsAdminAdjustmentOnlyWhenPresent() {
        val stats = ServerLoanStatistics(adjustedPrincipal = 5_000.0, adjustedInterest = -300.0)

        val lines = ServerLoanStatisticsView.lines(stats)

        assertEquals("§7運営の調整: 元金 +5,000円 / 利息 -300円", lines.last())
        assertTrue(lines.size <= 10, "チャットを開かずに全体が見える行数に収める")
    }
}
