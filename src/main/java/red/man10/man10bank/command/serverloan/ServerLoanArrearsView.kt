package red.man10.man10bank.command.serverloan

import red.man10.man10bank.api.model.response.ServerLoanArrearsItem
import red.man10.man10bank.util.BalanceFormats
import red.man10.man10bank.util.DateFormats

/**
 * 延滞中・滞納中のリボの一覧（/bankop serverloan overdue / delinquent）の、チャット表示用の文言。
 *
 * 1 件を 1 行にし、本垢の名前をクリックすると /bankop serverloan info が出るようにする（ボタンにするのは呼び出し側）。
 * その状態がいつからかは、名前にカーソルを合わせると出る。
 * チャットを開かなくても全体が見えるよう、見出し + 8 件 + ページの案内の 10 行に収める。
 */
object ServerLoanArrearsView {

    /** 1 ページに出す件数。 */
    const val PAGE_SIZE = 8

    /** 一覧の種類。label は見出しに出す呼び名、action は /bankop serverloan の後ろに付ける名前。 */
    enum class Kind(val label: String, val action: String) {
        OVERDUE("延滞中", "overdue"),
        DELINQUENT("滞納中", "delinquent"),
    }

    /** ページの数（1 件も無ければ 1）。 */
    fun pageCount(total: Int): Int = if (total <= 0) 1 else (total + PAGE_SIZE - 1) / PAGE_SIZE

    /** page（1 始まり）に出す分。範囲を外れたページは、最後のページを出す。 */
    fun pageItems(items: List<ServerLoanArrearsItem>, page: Int): List<ServerLoanArrearsItem> {
        val index = page.coerceIn(1, pageCount(items.size)) - 1
        return items.drop(index * PAGE_SIZE).take(PAGE_SIZE)
    }

    fun title(kind: Kind, total: Int, page: Int): String {
        val pages = pageCount(total)
        val pageText = if (pages > 1) " ${page.coerceIn(1, pages)}/$pages" else ""
        return "§e§n == ${kind.label}のリボ（${total}件）$pageText =="
    }

    fun empty(kind: Kind): String = "§7${kind.label}のリボはありません"

    /**
     * 名前の後ろに続ける、元金と利息。
     * 名前と 2 つの金額を 1 行に収めるため、金額を太字にせず、いつからかは行に出さない（[hover] に出す）。
     */
    fun detail(item: ServerLoanArrearsItem): String =
        "§7元金 §e${BalanceFormats.amount(item.principal)}円 §7利息 §e${BalanceFormats.amount(item.interest)}円"

    /** 名前にカーソルを合わせたときの説明。いつからその状態かと、クリックで何が起きるか。 */
    fun hover(kind: Kind, item: ServerLoanArrearsItem): String {
        val since = item.since?.let { "${DateFormats.toDate(it)} から${kind.label}\n" } ?: ""
        return "${since}クリックで ${item.player} のリボの状態を表示"
    }

    /** 名前をクリックしたときに実行するコマンド。 */
    fun infoCommand(item: ServerLoanArrearsItem): String = "/bankop serverloan info ${item.player}"
}
