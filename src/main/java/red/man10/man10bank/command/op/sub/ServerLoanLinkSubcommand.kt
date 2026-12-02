package red.man10.man10bank.command.op.sub

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import red.man10.man10bank.Man10Bank
import red.man10.man10bank.api.model.response.ServerLoanContract
import red.man10.man10bank.command.op.BankOpSubcommand
import red.man10.man10bank.command.serverloan.ServerLoanArrearsView
import red.man10.man10bank.command.serverloan.ServerLoanContractView
import red.man10.man10bank.command.serverloan.ServerLoanStatisticsView
import red.man10.man10bank.service.PlayerLookupService
import red.man10.man10bank.service.PlayerLookupService.ResolvedPlayer
import red.man10.man10bank.service.ServerLoanService
import red.man10.man10bank.util.BalanceFormats
import red.man10.man10bank.util.ChatLines
import red.man10.man10bank.util.Messages
import red.man10.man10bank.util.RateFormats
import red.man10.man10bank.util.errorMessage

/**
 * /bankop serverloan - リボのサブ垢・連帯保証人と金利を運営が操作し、リボ全体の統計を表示する。
 * - info <プレイヤー>: そのプレイヤーが使っているリボの残債・日利・延滞中か滞納中かと、本垢・サブ垢・連帯保証人・確認待ちの依頼を表示
 * - link <追加するプレイヤー> <本垢> [resetlimit]: 本人たちの手続きなしで、本垢のリボに追加する（延滞中でも可）。
 *   追加するプレイヤーの残債は本垢のリボへ合算される。resetlimit を付けると、罰則としてリボの借入枠を初期枠に戻す。
 *   登録していないサブ垢を見つけたときに使う。
 * - unlink <プレイヤー>: リボから外す（確認待ちの依頼も取り消す）。リボに残債があっても行える。合算した残債は戻らない。
 * - rate <プレイヤー> <日利%>: そのプレイヤーが使っているリボの日利を変える（例: 2%。0% にすると利息が付かない）。
 *   残債があるリボだけが対象。設定と違う日利にしたリボは、完済するまで追加で借りられず、完済して借り直すと設定の日利に戻る。
 * - applyrate confirm: 残債があるすべてのリボの日利を、今の設定の日利に書き換える。
 *   金利の設定を変えても、借りている最中のリボの日利は変わらない。既存のリボにも適用したいときに使う。
 * - stats: 新しいリボ全体の統計（借入元金・返済元金・発生利息・支払利息の累計と支払率、今の残り）を表示する。旧リボは含まない。
 * - overdue [ページ] / delinquent [ページ]: 延滞中・滞納中のリボの一覧を、残債が多い順に表示する。名前をクリックすると info が出る。
 *   いつから延滞・滞納しているかは、名前にカーソルを合わせると出る。
 *
 * 延滞の状態は本垢のリボのものを共有するため、延滞しているアカウントがあるときは、そちらを本垢に指定する。
 */
class ServerLoanLinkSubcommand(
    private val plugin: Man10Bank,
    private val scope: CoroutineScope,
    private val service: ServerLoanService,
    private val playerLookup: PlayerLookupService,
) : BankOpSubcommand {

    override val name: String = "serverloan"
    override val usage: String =
        "/bankop serverloan <info <player>|link <追加するplayer> <本垢> [resetlimit]|unlink <player>|rate <player> <日利%>|applyrate confirm|stats|overdue [ページ]|delinquent [ページ]> - リボのサブ垢・連帯保証人と金利の操作、統計と延滞・滞納の一覧の表示"

    override fun handle(sender: CommandSender, args: List<String>): Boolean {
        when (args.getOrNull(1)?.lowercase()) {
            "info" -> info(sender, args.getOrNull(2))
            "link" -> link(sender, args.getOrNull(2), args.getOrNull(3), args.getOrNull(4))
            "unlink" -> unlink(sender, args.getOrNull(2))
            "rate" -> rate(sender, args.getOrNull(2), args.getOrNull(3))
            "applyrate" -> applyRate(sender, args.getOrNull(2))
            "stats" -> stats(sender)
            "overdue" -> arrears(sender, ServerLoanArrearsView.Kind.OVERDUE, args.getOrNull(2))
            "delinquent" -> arrears(sender, ServerLoanArrearsView.Kind.DELINQUENT, args.getOrNull(2))
            else -> Messages.warn(sender, "使い方: $usage")
        }
        return true
    }

    override fun tabComplete(sender: CommandSender, args: List<String>): List<String> {
        if (args.size <= 1) return ACTIONS
        val players = Bukkit.getOnlinePlayers().map { it.name }.sorted()
        return when (args[0].lowercase()) {
            "info", "unlink" -> if (args.size == 2) players else emptyList()
            "link" -> when (args.size) {
                2, 3 -> players
                4 -> listOf(RESET_LIMIT_FLAG)
                else -> emptyList()
            }
            "rate" -> if (args.size == 2) players else emptyList()
            "applyrate" -> if (args.size == 2) listOf(CONFIRM_FLAG) else emptyList()
            else -> emptyList()
        }
    }

    private fun info(sender: CommandSender, targetName: String?) {
        if (targetName.isNullOrBlank()) {
            Messages.warn(sender, "使い方: /bankop serverloan info <player>")
            return
        }
        scope.launch {
            val target = resolve(sender, targetName) ?: return@launch
            val result = service.contract(target.uuid)
            val contract = result.getOrNull()
            if (contract == null) {
                Messages.error(plugin, sender, "リボの状態の取得に失敗しました: ${result.errorMessage()}")
                return@launch
            }
            sendContract(sender, "§e§n == ${target.name} のリボ（サブ垢・連帯保証人） ==", target, contract, loanLines(target))
        }
    }

    /** info の先頭に出す、残債と日利の行。旧リボが残っているプレイヤーは旧リボを出す。取得できなければ空。 */
    private suspend fun loanLines(target: ResolvedPlayer): List<String> {
        val loan = service.get(target.uuid).getOrNull() ?: return emptyList()
        val debt = BalanceFormats.coloredYen(loan.borrowAmount ?: 0.0)
        if (loan.legacy) return listOf("§6旧リボの残債: $debt §7（利息なし・借入不可）")

        val info = service.paymentInfo(target.uuid).getOrNull()
        val rate = info?.dailyInterestRate?.let { RateFormats.percent(it) } ?: "不明"
        val lines = mutableListOf("§b残債: $debt §7/ 日利: §f$rate")
        // どちらの行も、既定のチャット幅で折り返さない長さにしている。
        if (loan.delinquent) {
            lines += "§4滞納中 §7（利息停止。完済まで借入・出金不可）"
        } else if (service.isOverdue(target.uuid).getOrNull() == true) {
            // 延滞の照会は滞納中も true を返すので、滞納ではないときだけ延滞として出す。
            lines += "§c延滞中 §7（借入・出金不可。失敗分を毎日回収）"
        }
        val current = info?.currentDailyInterestRate
        if (info != null && info.interestRateChanged && current != null) {
            lines += "§c今の設定は日利 ${RateFormats.percent(current)}（完済まで借入不可）"
        }
        return lines
    }

    private fun rate(sender: CommandSender, targetName: String?, rateText: String?) {
        val rate = rateText?.let { RateFormats.parsePercent(it) }
        if (targetName.isNullOrBlank() || rate == null) {
            Messages.warn(sender, "使い方: /bankop serverloan rate <player> <日利%>（例: 2%。0%〜100% で、% を付けて指定）")
            return
        }
        scope.launch {
            val target = resolve(sender, targetName) ?: return@launch
            val result = service.setInterestRate(target.uuid, rate)
            val loan = result.getOrNull()
            if (loan == null) {
                Messages.error(plugin, sender, "日利を変更できませんでした: ${result.errorMessage()}")
                return@launch
            }
            Messages.sendMultiline(plugin, sender, listOf(
                "§a${loan.player} のリボの日利を ${RateFormats.percent(loan.dailyInterestRate ?: rate)} にしました",
                "§7設定と違う日利の間は、完済まで追加で借りられません",
                "§7完済して借り直すと、設定の日利に戻ります",
            ).joinToString("\n"))
        }
    }

    private fun applyRate(sender: CommandSender, flag: String?) {
        if (!flag.equals(CONFIRM_FLAG, ignoreCase = true)) {
            Messages.sendMultiline(sender, listOf(
                "§e残債がある全リボの日利を、今の設定に書き換えます",
                "§7- 個別に変えた日利も上書きします",
                "§7- 実行するには、次のコマンドを入力",
                "§f/bankop serverloan applyrate $CONFIRM_FLAG",
            ).joinToString("\n"))
            return
        }
        scope.launch {
            val result = service.applyInterestRate()
            val updated = result.getOrNull()
            if (updated == null) {
                Messages.error(plugin, sender, "日利の一括適用に失敗しました: ${result.errorMessage()}")
                return@launch
            }
            Messages.send(plugin, sender, "§a今の設定の日利を ${updated} 件のリボに適用しました")
        }
    }

    private fun stats(sender: CommandSender) {
        scope.launch {
            val result = service.statistics()
            val stats = result.getOrNull()
            if (stats == null) {
                Messages.error(plugin, sender, "リボの統計の取得に失敗しました: ${result.errorMessage()}")
                return@launch
            }
            Messages.sendMultiline(plugin, sender, ServerLoanStatisticsView.lines(stats).joinToString("\n"))
        }
    }

    /** 延滞中・滞納中のリボの一覧。名前をクリックすると、そのプレイヤーの info を表示する。 */
    private fun arrears(sender: CommandSender, kind: ServerLoanArrearsView.Kind, pageText: String?) {
        val page = pageText?.toIntOrNull() ?: 1
        if (pageText != null && (pageText.toIntOrNull() == null || page < 1)) {
            Messages.warn(sender, "使い方: /bankop serverloan ${kind.action} [ページ]")
            return
        }
        scope.launch {
            val result = service.arrears()
            val arrears = result.getOrNull()
            if (arrears == null) {
                Messages.error(plugin, sender, "${kind.label}のリボの一覧の取得に失敗しました: ${result.errorMessage()}")
                return@launch
            }
            val items = when (kind) {
                ServerLoanArrearsView.Kind.OVERDUE -> arrears.overdue
                ServerLoanArrearsView.Kind.DELINQUENT -> arrears.delinquent
            }
            val lines = ChatLines().text(ServerLoanArrearsView.title(kind, items.size, page))
            if (items.isEmpty()) {
                lines.text(ServerLoanArrearsView.empty(kind))
            }
            ServerLoanArrearsView.pageItems(items, page).forEach { item ->
                lines.row(
                    ChatLines.runButton("§b§n${item.player}", ServerLoanArrearsView.infoCommand(item), ServerLoanArrearsView.hover(kind, item)),
                    ChatLines.label(ServerLoanArrearsView.detail(item)),
                )
            }
            val pages = ServerLoanArrearsView.pageCount(items.size)
            val current = page.coerceIn(1, pages)
            if (current < pages) {
                lines.row(ChatLines.runButton(
                    "§b§l§n[次のページ]", "/bankop serverloan ${kind.action} ${current + 1}", "${current + 1} ページ目を表示"))
            }
            lines.send(plugin, sender)
        }
    }

    private fun link(sender: CommandSender, memberName: String?, ownerName: String?, flag: String?) {
        if (memberName.isNullOrBlank() || ownerName.isNullOrBlank() || (flag != null && !flag.equals(RESET_LIMIT_FLAG, ignoreCase = true))) {
            Messages.warn(sender, "使い方: /bankop serverloan link <追加するplayer> <本垢> [$RESET_LIMIT_FLAG]")
            return
        }
        val resetLimit = flag != null
        scope.launch {
            val member = resolve(sender, memberName) ?: return@launch
            val owner = resolve(sender, ownerName) ?: return@launch
            val result = service.forceLink(member.uuid, owner.uuid, sender.name, resetLimit)
            val contract = result.getOrNull()
            if (contract == null) {
                Messages.error(plugin, sender, "リボへの追加に失敗しました: ${result.errorMessage()}")
                return@launch
            }
            val penalty = if (resetLimit) "（リボの借入枠を初期枠に戻しました）" else ""
            sendContract(sender, "§a${member.name} を ${owner.name} のリボに追加しました$penalty", member, contract)
        }
    }

    private fun unlink(sender: CommandSender, targetName: String?) {
        if (targetName.isNullOrBlank()) {
            Messages.warn(sender, "使い方: /bankop serverloan unlink <player>")
            return
        }
        scope.launch {
            val target = resolve(sender, targetName) ?: return@launch
            val result = service.forceUnlink(target.uuid, sender.name)
            val contract = result.getOrNull()
            if (contract == null) {
                Messages.error(plugin, sender, "リボから外せませんでした: ${result.errorMessage()}")
                return@launch
            }
            sendContract(sender, "§a${target.name} をリボから外しました（合算した残債は元に戻りません）", target, contract)
        }
    }

    private suspend fun resolve(sender: CommandSender, name: String): ResolvedPlayer? {
        val resolved = playerLookup.resolve(name)
        val target = resolved.getOrNull()
        if (target == null) {
            Messages.error(plugin, sender, playerLookup.failureMessage(name, resolved))
        }
        return target
    }

    private fun sendContract(
        sender: CommandSender, header: String, target: ResolvedPlayer, contract: ServerLoanContract, loanLines: List<String> = emptyList(),
    ) {
        val lines = listOf(header) + loanLines + ServerLoanContractView.lines(contract, target.uuid, target.name)
        Messages.sendMultiline(plugin, sender, lines.joinToString("\n"))
    }

    private companion object {
        const val RESET_LIMIT_FLAG = "resetlimit"
        const val CONFIRM_FLAG = "confirm"
        val ACTIONS = listOf("info", "link", "unlink", "rate", "applyrate", "stats", "overdue", "delinquent")
    }
}
