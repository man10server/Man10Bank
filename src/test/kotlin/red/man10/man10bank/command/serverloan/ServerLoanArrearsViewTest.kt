package red.man10.man10bank.command.serverloan

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import red.man10.man10bank.api.model.response.ServerLoanArrearsItem
import red.man10.man10bank.command.serverloan.ServerLoanArrearsView.Kind

@DisplayName("ServerLoanArrearsView のテスト")
class ServerLoanArrearsViewTest {

    private fun items(count: Int): List<ServerLoanArrearsItem> =
        (1..count).map { ServerLoanArrearsItem(uuid = "u$it", player = "player$it", principal = 1000.0 * it) }

    @Test
    @DisplayName("見出しに種類と件数を出し、2 ページ以上あるときだけページを添える")
    fun titleShowsKindCountAndPage() {
        assertEquals("§e§n == 延滞中のリボ（3件） ==", ServerLoanArrearsView.title(Kind.OVERDUE, 3, 1))
        assertEquals("§e§n == 滞納中のリボ（0件） ==", ServerLoanArrearsView.title(Kind.DELINQUENT, 0, 1))
        assertEquals("§e§n == 延滞中のリボ（20件） 2/3 ==", ServerLoanArrearsView.title(Kind.OVERDUE, 20, 2))
    }

    @Test
    @DisplayName("1 ページに 8 件ずつ出し、範囲を外れたページは最後のページを出す")
    fun pagesHoldEightItems() {
        val all = items(20)

        assertEquals(3, ServerLoanArrearsView.pageCount(20))
        assertEquals(1, ServerLoanArrearsView.pageCount(0))
        assertEquals((1..8).map { "player$it" }, ServerLoanArrearsView.pageItems(all, 1).map { it.player })
        assertEquals((17..20).map { "player$it" }, ServerLoanArrearsView.pageItems(all, 3).map { it.player })
        assertEquals((17..20).map { "player$it" }, ServerLoanArrearsView.pageItems(all, 99).map { it.player })
        assertEquals(emptyList<String>(), ServerLoanArrearsView.pageItems(emptyList(), 1).map { it.player })
    }

    @Test
    @DisplayName("1 件の行に元金と利息を出し、いつからかは名前の説明（ホバー）に出す")
    fun detailShowsAmountsAndHoverShowsSince() {
        val item = ServerLoanArrearsItem(
            uuid = "u", player = "Test", principal = 100_000.0, interest = 200_000.0, borrowAmount = 300_000.0,
            since = "2026-12-01T03:00:05Z",
        )

        assertEquals("§7元金 §e100,000円 §7利息 §e200,000円", ServerLoanArrearsView.detail(item))

        val hover = ServerLoanArrearsView.hover(Kind.DELINQUENT, item)
        assertEquals(true, hover.startsWith("2026-12-0"))
        assertEquals(true, hover.contains(" から滞納中\n"))
        assertEquals(true, hover.endsWith("クリックで Test のリボの状態を表示"))
        assertEquals("クリックで Test のリボの状態を表示", ServerLoanArrearsView.hover(Kind.OVERDUE, item.copy(since = null)))
    }

    @Test
    @DisplayName("名前をクリックすると、そのプレイヤーの info を実行する")
    fun infoCommandTargetsThePlayer() {
        val item = ServerLoanArrearsItem(uuid = "u", player = "Test")

        assertEquals("/bankop serverloan info Test", ServerLoanArrearsView.infoCommand(item))
        assertEquals("延滞中のリボはありません", ServerLoanArrearsView.empty(Kind.OVERDUE).removePrefix("§7"))
    }
}
