package red.man10.man10bank.command.serverloan

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import red.man10.man10bank.Man10Bank
import red.man10.man10bank.api.model.response.PaymentInfoResponse
import red.man10.man10bank.api.model.response.ServerLoan
import red.man10.man10bank.command.BaseCommand
import red.man10.man10bank.service.ServerLoanService
import red.man10.man10bank.util.BalanceFormats
import red.man10.man10bank.util.ChatLines
import red.man10.man10bank.util.Messages
import red.man10.man10bank.util.DateFormats
import red.man10.man10bank.util.RateFormats
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * /mrevo コマンド。
 * - /mrevo: 借入状況の概要 + サブ垢・連帯保証人の状態 + 操作のボタン
 * - /mrevo borrow <金額>: 借入
 * - /mrevo pay <金額>: 返済
 * - /mrevo payment <金額>: 毎週の支払額の設定（最低返済額より少ない額は設定できない）
 * - /mrevo log <ページ>: ログ表示（ページ）
 * - /mrevo add <プレイヤー>: サブ垢・連帯保証人の追加（[ServerLoanLinkHandler]）
 * - /mrevo link ...: サブ垢・連帯保証人の状態の表示、依頼への同意など（[ServerLoanLinkHandler]）
 * - /mrevo help: ヘルプ
 *
 * 旧リボ（以前の仕組みで借りたまま残っている残債）があるプレイヤーには、同じ画面に旧リボを表示する。
 * 旧リボが残っている間は borrow ができず、pay / payment / log は旧リボに対して行われる。
 */
class ServerLoanCommand(
    private val plugin: Man10Bank,
    private val scope: CoroutineScope,
    private val service: ServerLoanService,
    private val linkHandler: ServerLoanLinkHandler,
) : BaseCommand(
    allowPlayer = true,
    allowConsole = false,
    allowGeneralUser = true,
    requiredPermission = "man10bank.serverloan",
) {

    companion object {
        private const val CONFIRM_WINDOW_MS = 30_000L
        // 借入確認待ちMapは非メインスレッドのコルーチン(handleBorrowWithConfirm)からも読み書きされるため
        // スレッドセーフにする（DESIGN 3.5）。
        private val borrowConfirmations: MutableMap<UUID, PendingBorrow> = ConcurrentHashMap()
    }

    private data class PendingBorrow(
        val amount: Double,
        val expiresAt: Long,
    ) {
        fun isExpired(now: Long): Boolean = now > expiresAt
        fun matches(amount: Double): Boolean = this.amount == amount
    }

    override fun execute(sender: CommandSender, label: String, args: Array<out String>): Boolean {
        val player = sender as Player
        if (args.isEmpty()) {
            scope.launch { showSummary(player) }
            return true
        }

        val sub = args[0].lowercase()
        when (sub) {
            "help" -> { sendHelp(sender); return true }
            "borrow" -> {
                if (args.size < 2) { Messages.warn(player, "使い方: /mrevo borrow <金額>"); return true }
                val amount = parseDouble(player, args[1]) ?: return true
                scope.launch { handleBorrowWithConfirm(player, amount, args[1]) }
                return true
            }
            "pay" -> {
                if (args.size < 2) { Messages.warn(player, "使い方: /mrevo pay <金額>"); return true }
                val amount = parseDouble(player, args[1]) ?: return true
                scope.launch { service.repay(player, amount) }
                return true
            }
            "payment" -> {
                if (args.size < 2) { Messages.warn(player, "使い方: /mrevo payment <金額>"); return true }
                val amount = parseDouble(player, args[1]) ?: return true
                scope.launch { service.setPaymentAmount(player, amount) }
                return true
            }
            "log" -> {
                val page = args.getOrNull(1)?.toIntOrNull() ?: 0
                val limit = 10
                scope.launch { showLogs(player, page, limit) }
                return true
            }
            "add" -> {
                linkHandler.handleInvite(player, args.drop(1))
                return true
            }
            "link" -> {
                linkHandler.handleLink(player, args.drop(1))
                return true
            }
            else -> sendHelp(sender)
        }
        return true
    }

    override fun tabComplete(sender: CommandSender, label: String, args: Array<out String>): List<String> {
        if (args.isEmpty()) return emptyList()
        return when {
            args.size == 1 -> listOf("help", "borrow", "pay", "payment", "log", "add", "link")
            args[0].lowercase() == "add" -> linkHandler.tabCompleteInvite(args.drop(1))
            args[0].lowercase() == "link" -> linkHandler.tabCompleteLink(args.drop(1))
            else -> emptyList()
        }
    }

    /**
     * /mrevo borrow の二重実行確認つき処理。
     * @param amountText プレイヤーが入力した金額の文字列（確定ボタンで同じコマンドを実行するために使う）。
     */
    private suspend fun handleBorrowWithConfirm(player: Player, amount: Double, amountText: String) {
        val key = player.uniqueId
        val now = System.currentTimeMillis()
        val pending = borrowConfirmations[key]
        // handleBorrowWithConfirm は scope.launch（非メインスレッド）から呼ばれるため、
        // プレイヤー通知はメインへディスパッチする3引数版を使う（DESIGN 3.5）。
        // 旧リボが残っている間は借りられない。借入上限の話をする前に、そのことを伝える。
        val loan = service.get(player).getOrNull()
        if (loan != null && loan.legacy) {
            ChatLines()
                .text("§c旧リボを完済するまで、新しく借りることはできません")
                .text("§7旧リボの残債: ${BalanceFormats.coloredYen(loan.borrowAmount ?: 0.0)}")
                .text("§7返済するには §f/mrevo pay <金額>")
                .send(plugin, player)
            return
        }
        // 滞納中は、残債をすべて返すまで借りられない。
        if (loan != null && loan.delinquent) {
            ChatLines()
                .text("§c滞納中のため、完済するまで借りることはできません")
                .text("§7残債: ${BalanceFormats.coloredYen(loan.borrowAmount ?: 0.0)}")
                .text("§7返済するには §f/mrevo pay <金額>")
                .send(plugin, player)
            return
        }
        // 借りた後に金利の設定が変わった場合は、今の残債（以前の金利のまま）を完済するまで借りられない。
        val info = service.paymentInfo(player).getOrNull()
        if (info != null && info.interestRateChanged) {
            val lines = ChatLines().text("§c金利が変わったため、完済まで借りられません")
            val oldRate = info.dailyInterestRate
            val newRate = info.currentDailyInterestRate
            if (oldRate != null && newRate != null) {
                lines.text("§7今の残債の日利: §f${RateFormats.percent(oldRate)} §7/ 完済後に借りる分: §f${RateFormats.percent(newRate)}")
            }
            lines.text("§7返済するには §f/mrevo pay <金額>").send(plugin, player)
            return
        }
        val limit = service.borrowLimit(player).getOrNull()
        if (limit == null) {
            Messages.error(plugin, player, "借入上限の取得に失敗しました。")
            return
        }
        if (amount > limit) {
            Messages.error(plugin, player, "借入上限を超えています。上限: ${BalanceFormats.coloredYen(limit)}")
            return
        }

        if (pending == null || !pending.matches(amount) || pending.isExpired(now)) {
            borrowConfirmations[key] = PendingBorrow(amount, now + CONFIRM_WINDOW_MS)
            ChatLines()
                .text("§l以下の内容で借入を実行します")
                .text("§7- 借入金額: §e§l${BalanceFormats.coloredYen(amount)}")
                .texts(ServerLoanLinkHandler.RULE_LINES)
                .row(
                    ChatLines.runButton("§a§l§n[借入を確定する]", "/mrevo borrow $amountText", "この内容で借りる"),
                    ChatLines.label("§7←${CONFIRM_WINDOW_MS / 1000}秒以内にクリック"),
                )
                .send(plugin, player)
            return
        }

        // 確認済み
        borrowConfirmations.remove(key)
        service.borrow(player, amount)
        return
    }

    private suspend fun showSummary(player: Player) {
        val getRes = service.get(player)
        val limitRes = service.borrowLimit(player)
        val paymentInfoRes = service.paymentInfo(player)
        val contract = service.contract(player.uniqueId).getOrNull()
        val lines = mutableListOf("§e§n == Man10 Revolving Loan ==")

        val loan = getRes.getOrNull()
        val info = paymentInfoRes.getOrNull()
        val borrow = BalanceFormats.coloredYen(loan?.borrowAmount?: 0.0)
        val daily = BalanceFormats.coloredYen(info?.dailyInterestPerDay?: 0.0)
        val borrowLimit = BalanceFormats.coloredYen(limitRes.getOrNull() ?: 0.0)
        val last = loan?.lastPayDate?.let { DateFormats.toDate(it) } ?: "なし"
        val next = info?.nextRepayDate?.let { DateFormats.toDate(it) } ?: "なし"
        // チャットを開かなくても全体が見えるよう、概要は10行に収める（日利息は借入額の行に、返済日は1行にまとめる）。
        if (loan != null && loan.legacy) {
            // 旧リボ: 利息が付かず、借りられないので、借入上限の代わりに旧リボであることを出す。
            lines += "§6§l【旧リボ】§f完済するまで新しく借りられません"
            lines += "§b借入額: $borrow §7（利息なし）"
        } else if (loan != null && loan.delinquent) {
            // 滞納中: 利息が止まり、借入と出金ができない。定期返済の代わりに、銀行に入ったお金が毎日回収される。
            lines += "§4§l【滞納中】§f完済するまで借入・出金ができません"
            lines += "§b借入額: $borrow §7（利息は止まっています）"
        } else {
            // 日利はリボごとに決まる（借り始めたときの設定値）ので、利息の額と一緒に出す。
            val rate = info?.dailyInterestRate?.let { "日利${RateFormats.percent(it)}" } ?: "日利息"
            lines += "§b借入額: $borrow §7（$rate $daily§7）"
        }
        if (loan != null && loan.delinquent) {
            // 滞納中は定期返済を行わないので、次回支払額・借入上限・次回の返済日の代わりに、回収と解除後の扱いを出す。
            lines += "§b返済: §f銀行に入ったお金を毎日回収します"
            lines += "§7完済すると滞納は解除され、借入上限は最初の額に戻ります"
            lines += "§b返済日: §7前回 §f$last"
        } else {
            lines += nextPaymentLine(loan, info)
            if (loan == null || !loan.legacy) {
                // 金利の設定が変わった後は、完済するまで借りられないので、借入上限の代わりにそのことを出す。
                lines += if (info != null && info.interestRateChanged) {
                    "§c金利が変わったため、完済まで借りられません"
                } else {
                    "§b借入上限: $borrowLimit"
                }
            }
            lines += "§b返済日: §7前回 §f$last §7/ 次回 §f$next"
        }
        // サブ垢・連帯保証人の状態と、操作のボタンを続けて出す（旧リボの間は、届いている依頼とヘルプだけ）
        val screen = ChatLines().texts(lines)
        if (loan != null && loan.legacy) {
            linkHandler.appendLegacySummary(screen, contract)
        } else {
            linkHandler.appendSummary(screen, player, contract)
        }
        screen.send(plugin, player)
    }

    /**
     * 次回の定期返済で引き落とされる額の行。その額が何で決まったか（設定した額・最低返済額・残債の全額）を添える。
     * 支払額の設定と実際に引き落とされる額を別々の行に出すと、食い違って見えることがあるので、1行にまとめている。
     * （設定は最低返済額以上でしかできないが、設定した後に残債や利息が増えると、最低返済額のほうが大きくなる。）
     */
    private fun nextPaymentLine(loan: ServerLoan?, info: PaymentInfoResponse?): String {
        val setting = loan?.paymentAmount ?: 0.0
        // 返済情報を取得できなかったときは、設定だけを出す。
        val next = info?.nextPaymentAmount ?: return "§b支払額(設定): ${BalanceFormats.coloredYen(setting)}"
        val debt = loan?.borrowAmount ?: 0.0
        val reason = when {
            debt <= 0.0 -> null
            // 旧リボで支払額が未設定のとき（新しいリボは最低返済額があるので 0 にならない）
            next <= 0.0 -> "未設定。/mrevo payment で設定"
            next >= debt -> "残債の全額"
            setting >= next -> "設定した額"
            else -> "最低返済額"
        }
        return "§b次回支払額: ${BalanceFormats.coloredYen(next)}" + (reason?.let { " §7（$it）" } ?: "")
    }

    private fun sendHelp(sender: CommandSender) {
        val lines = listOf(
            "§b/mrevo §7- ステータスを表示（借入状況/上限）",
            "§b/mrevo borrow <金額> §7- 借入",
            "§b/mrevo pay <金額> §7- 返済",
            "§b/mrevo payment <金額> §7- 毎週の支払額を設定（最低返済額以上）",
            "§b/mrevo log [ページ] §7- ログ表示",
        ) + linkHandler.helpLines()
        Messages.sendMultiline(sender, lines.joinToString("\n"))
    }

    /**
     * ログ取得と表示（ページング）。
     */
    private suspend fun showLogs(player: Player, page: Int, limit: Int) {
        val res = service.logs(player, limit, page * limit)
        if (res.isSuccess) {
            val lines = res.getOrNull().orEmpty().map { log ->
                val date = log.date?.let { DateFormats.toDateTime(it) } ?: "-"
                val action = log.action
                val amount = log.amount?.let { BalanceFormats.coloredYen(it) } ?: "-"
                "$date §b${action} §7${amount}"
            }
            plugin.server.scheduler.runTask(plugin, Runnable {
                showPaged(player, lines, page, "mrevo log")
            })
        } else {
            val msg = res.exceptionOrNull()?.message ?: "ログの取得に失敗しました。"
            Messages.error(plugin, player, msg)
        }
    }

    /**
     * 金額のパースとバリデーション（正の数）。
     * 不正な場合はエラーメッセージを表示して null を返す。
     */
    private fun parseDouble(player: Player, text: String): Double? {
        val value = text.toDoubleOrNull()
        if (value == null) {
            Messages.error(player, "金額が数値ではありません。")
            return null
        }
        if (value <= 0.0) {
            Messages.error(player, "金額が不正です。正の数を指定してください。")
            return null
        }
        return value
    }
}
