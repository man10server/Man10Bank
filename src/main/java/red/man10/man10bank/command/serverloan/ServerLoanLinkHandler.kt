package red.man10.man10bank.command.serverloan

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import red.man10.man10bank.Man10Bank
import red.man10.man10bank.api.model.response.ServerLoanContract
import red.man10.man10bank.service.PlayerLookupService
import red.man10.man10bank.service.PlayerLookupService.ResolvedPlayer
import red.man10.man10bank.service.ServerLoanService
import red.man10.man10bank.util.BalanceFormats
import red.man10.man10bank.util.ChatLines
import red.man10.man10bank.util.Messages
import red.man10.man10bank.util.errorMessage
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * リボを他のプレイヤーと一緒に使う手続き: サブ垢の登録と、連帯保証人の追加。
 * どちらも仕組みは同じで、追加されたプレイヤーは本垢のリボ（残債・借入枠・延滞の状態）を共有し、借金の責任を一緒に負う。
 *
 * 手続きの流れ
 *  1. 本垢が `/mrevo sub <プレイヤー>`（サブ垢）または `/mrevo guarantor <プレイヤー>`（連帯保証人）で追加を依頼する。
 *  2. 追加される側が `/mrevo link accept` で内容を確認し、同意すると参加が決まる。断るときは `/mrevo link decline`。
 *
 * そのほか
 *  - `/mrevo link`: 状態の表示
 *  - `/mrevo link cancel <プレイヤー>`: 本垢が、確認待ちの依頼を取り消す
 *  - `/mrevo link leave`: 参加しているリボから抜ける（リボの残債が 0 のときだけ）
 *
 * 銀行サーバーの API は「参加する側が申請し、本垢が承認する」形なので、次のように読み替えて使う。
 *  - 本垢の依頼    = 追加される側の名義で申請を作る（サーバーの「承認待ち」= 相手の確認待ち）
 *  - 相手の同意    = その申請を承認する
 *  - サブ垢か連帯保証人かは、サーバーに保存されない。依頼するときの説明の出し分けにだけ使う。
 */
class ServerLoanLinkHandler(
    private val plugin: Man10Bank,
    private val scope: CoroutineScope,
    private val service: ServerLoanService,
    private val playerLookup: PlayerLookupService,
) {

    /** 追加のしかた。 */
    enum class Kind(val command: String, val noun: String, val verb: String) {
        SUB("sub", "サブ垢", "登録"),
        GUARANTOR("guarantor", "連帯保証人", "追加"),
    }

    private enum class ConfirmAction { INVITE_SUB, INVITE_GUARANTOR, ACCEPT }

    private data class PendingConfirm(val action: ConfirmAction, val target: UUID, val expiresAt: Long)

    // 確認待ちは非メインスレッドのコルーチンからも読み書きするためスレッドセーフにする（DESIGN 3.5）。
    private val confirmations: MutableMap<UUID, PendingConfirm> = ConcurrentHashMap()

    // ===== コマンドの入口 =====

    /** /mrevo sub <プレイヤー>、/mrevo guarantor <プレイヤー> */
    fun handleInvite(player: Player, kind: Kind, args: List<String>) {
        if (!service.ensureEnabled(player)) return
        val targetName = args.firstOrNull()
        if (targetName.isNullOrBlank()) {
            Messages.warn(player, "使い方: /mrevo ${kind.command} <プレイヤー>")
            return
        }
        withTarget(player, targetName) { inviteWithConfirm(player, kind, it) }
    }

    /** /mrevo link [accept|decline|cancel <プレイヤー>|leave] */
    fun handleLink(player: Player, args: List<String>) {
        if (!service.ensureEnabled(player)) return
        when (args.getOrNull(0)?.lowercase()) {
            null -> scope.launch { showStatus(player) }
            "accept" -> scope.launch { acceptWithConfirm(player) }
            "decline" -> scope.launch { decline(player) }
            "cancel" -> {
                val targetName = args.getOrNull(1)
                if (targetName.isNullOrBlank()) {
                    Messages.warn(player, "使い方: /mrevo link cancel <プレイヤー>")
                    return
                }
                withTarget(player, targetName) { cancelInvite(player, it) }
            }
            "leave" -> scope.launch { leave(player) }
            else -> Messages.sendMultiline(player, helpLines().joinToString("\n"))
        }
    }

    fun tabCompleteInvite(args: List<String>): List<String> =
        if (args.size == 1) onlinePlayerNames() else emptyList()

    fun tabCompleteLink(args: List<String>): List<String> = when (args.size) {
        1 -> LINK_SUBCOMMANDS
        2 -> if (args[0].equals("cancel", ignoreCase = true)) onlinePlayerNames() else emptyList()
        else -> emptyList()
    }

    fun helpLines(): List<String> = listOf(
        "§b/mrevo sub <プレイヤー> §7- サブ垢を登録（必須）",
        "§b/mrevo guarantor <プレイヤー> §7- 連帯保証人を追加",
        "§b/mrevo link §7- サブ垢・連帯保証人の状態",
        "§b/mrevo link accept §7- 届いた依頼を確認して同意",
        "§b/mrevo link decline §7- 届いた依頼を断る",
        "§b/mrevo link cancel <プレイヤー> §7- 依頼を取り消す",
        "§b/mrevo link leave §7- リボから抜ける（残債0円のみ）",
    )

    // ===== /mrevo の概要に足す行 =====

    /**
     * /mrevo の概要の末尾に足す、サブ垢・連帯保証人の状態と操作ボタン。
     * 概要は全体で10行（チャットを開かなくても見える行数）に収めるので、ここで足すのは3行まで。
     */
    suspend fun appendSummary(lines: ChatLines, player: Player, contract: ServerLoanContract?) {
        val member = contract != null && ServerLoanContractView.isMember(contract, player.uniqueId)
        if (contract != null) {
            val inviter = ServerLoanContractView.inviterName(contract)
            if (member) {
                lines.text("§b参加中のリボ: §f${ServerLoanContractView.ownerName(contract)} §7（金額はリボ全体のもの）")
            } else {
                val members = ServerLoanContractView.memberNames(contract)
                val pending = ServerLoanContractView.pendingNames(contract)
                // 依頼が届いていて、自分のリボに誰もいないときは、依頼の3行を収めるためにこの行を省く。
                if (inviter == null || members.isNotEmpty() || pending.isNotEmpty()) {
                    val waiting = if (pending.isEmpty()) "" else " §e確認待ち: §f${pending.joinToString(", ")}"
                    lines.text("§bサブ垢・連帯保証人: ${if (members.isEmpty()) "§7なし" else "§f" + members.joinToString(", ")}$waiting")
                }
            }
            // 依頼が届いている間は、まずその確認をしてもらう（決まりの行と追加のボタンは出さない）。
            if (inviter != null) {
                appendInvite(lines, inviter, inviterDebt(contract))
                return
            }
        }
        lines.text(RULE_LINE)
        if (member) {
            lines.row(STATUS_BUTTON, HELP_BUTTON)
        } else {
            lines.row(SUB_BUTTON, GUARANTOR_SHORT_BUTTON, STATUS_BUTTON, HELP_BUTTON)
        }
    }

    /**
     * 届いている依頼を知らせる（ログイン時と、依頼された瞬間に同じサーバーにいたとき）。
     * @param inviterDebt 依頼者のリボの現在の残債。取得できなかった場合は null。
     */
    fun notifyInvite(player: Player, inviterName: String, inviterDebt: Double?) {
        val lines = ChatLines()
        appendInvite(lines, inviterName, inviterDebt)
        lines.send(plugin, player)
    }

    /** contract の持ち主に届いている依頼の、依頼者のリボの現在の残債。依頼が無い・取得できない場合は null。 */
    suspend fun inviterDebt(contract: ServerLoanContract): Double? {
        val invite = contract.outgoingRequest ?: return null
        return service.get(UUID.fromString(invite.ownerUuid)).getOrNull()?.borrowAmount
    }

    // 依頼された側が、確認の画面を開く前から相手の借入額を分かるように、通知にも残債を出す。
    private fun appendInvite(lines: ChatLines, inviterName: String, inviterDebt: Double?) {
        val debt = inviterDebt?.let { " §7/ 相手の残債 ${BalanceFormats.coloredYen(it)}" } ?: ""
        lines.text("§e§lリボへの追加の依頼が届いています")
        lines.text("§7依頼者 §f$inviterName$debt")
        lines.row(REVIEW_BUTTON, DECLINE_BUTTON)
    }

    // ===== 状態の表示 =====

    private suspend fun showStatus(player: Player) {
        val result = service.contract(player.uniqueId)
        val contract = result.getOrNull()
        if (contract == null) {
            Messages.error(plugin, player, "状態の取得に失敗しました: ${result.errorMessage()}")
            return
        }
        val lines = ChatLines().text("§e§n == サブ垢・連帯保証人 ==")
        appendStatus(lines, player, contract)
        lines.send(plugin, player)
    }

    /** 状態の行と、その状態でできる操作のボタン。 */
    private suspend fun appendStatus(lines: ChatLines, player: Player, contract: ServerLoanContract) {
        // 確認待ちの依頼は、取り消すボタンと並べて出すので、行の一覧からは外す。
        lines.texts(ServerLoanContractView.lines(contract, player.uniqueId, player.name, showPending = false))

        ServerLoanContractView.inviterName(contract)?.let { appendInvite(lines, it, inviterDebt(contract)) }
        if (ServerLoanContractView.isMember(contract, player.uniqueId)) {
            lines.row(LEAVE_BUTTON, ChatLines.label("§7残債が0円のときだけ"))
            return
        }
        ServerLoanContractView.pendingNames(contract).forEach { name ->
            lines.row(
                ChatLines.label("§e確認待ち: §f$name"),
                ChatLines.runButton("§c§l§n[取り消す]", "/mrevo link cancel $name", "$name への依頼を取り消す"),
            )
        }
        lines.text(RULE_LINE)
        lines.row(SUB_BUTTON, GUARANTOR_BUTTON)
    }

    // ===== 本垢: 追加を依頼する =====

    private suspend fun inviteWithConfirm(player: Player, kind: Kind, target: ResolvedPlayer) {
        if (target.uuid == player.uniqueId) {
            Messages.error(plugin, player, "自分自身を${kind.noun}に${kind.verb}することはできません。")
            return
        }
        val contractResult = service.contract(player.uniqueId)
        val contract = contractResult.getOrNull()
        if (contract == null) {
            Messages.error(plugin, player, "状態の取得に失敗しました: ${contractResult.errorMessage()}")
            return
        }
        if (ServerLoanContractView.isMember(contract, player.uniqueId)) {
            val owner = ServerLoanContractView.ownerName(contract)
            Messages.error(plugin, player, "リボに参加中のため${kind.verb}できません（本垢の $owner が行えます）")
            return
        }
        ServerLoanContractView.inviterName(contract)?.let {
            Messages.error(plugin, player, "$it からの依頼が届いています。先に /mrevo link で確認してください")
            return
        }

        val command = "/mrevo ${kind.command} ${target.name}"
        val action = if (kind == Kind.SUB) ConfirmAction.INVITE_SUB else ConfirmAction.INVITE_GUARANTOR
        if (!confirmed(player, action, target.uuid)) {
            // 連帯保証人が負う責任の大きさが分かるよう、追加の説明には本垢の今の残債も出す。
            val debt = if (kind == Kind.GUARANTOR) service.get(player.uniqueId).getOrNull()?.borrowAmount else null
            ChatLines()
                .texts(inviteExplanation(kind, target.name, debt))
                .text("§7- §f相手が同意すると${kind.verb}が完了します")
                .row(
                    ChatLines.runButton("§a§l§n[${kind.verb}を依頼する]", command, "${target.name} に確認を依頼する（やめる場合は何もしない）"),
                    ChatLines.label("§7←${CONFIRM_WINDOW_MS / 1000}秒以内にクリック"),
                )
                .send(plugin, player)
            return
        }

        // サーバーの API は「参加する側が申請する」形なので、追加される側の名義で申請を作る。
        val result = service.requestLink(target.uuid, player.uniqueId)
        if (result.isFailure) {
            Messages.error(plugin, player, "依頼できませんでした: ${result.errorMessage()}")
            return
        }
        val lines = ChatLines()
            .text("§a${target.name} に${kind.noun}の${kind.verb}を依頼しました")
            .text("§7相手が同意すると完了します（/mrevo link accept）")
        service.contract(player.uniqueId).getOrNull()?.let { appendStatus(lines, player, it) }
        lines.send(plugin, player)

        // 相手がこのサーバーにいれば、その場で知らせる（いなければ、次のログイン時か /mrevo で気づく）。
        val ownDebt = service.get(player.uniqueId).getOrNull()?.borrowAmount
        plugin.server.scheduler.runTask(plugin, Runnable {
            plugin.server.getPlayer(target.uuid)?.let { notifyInvite(it, player.name, ownDebt) }
        })
    }

    // チャットの既定の幅では、プレフィックスの後ろに全角25文字ほどしか入らない。
    // 説明は折り返さない長さにし、確認の画面全体がチャットを開かなくても見える10行に収まるようにする。
    private fun inviteExplanation(kind: Kind, target: String, debt: Double?): List<String> = when (kind) {
        Kind.SUB -> listOf(
            "§e§l== サブ垢の登録 ==",
            "§f$target §bをサブ垢としてリボに登録します",
            "§7- §fサブ垢の残債はあなたのリボに合算（戻せません）",
            "§7- §fサブ垢でもあなたのリボの枠で借りられます",
            "§7- §f返済は、足りない分をサブ垢の口座からも引き落とし",
            "§7- §f延滞するとサブ垢も借入・出金・送金が不可",
        )
        Kind.GUARANTOR -> listOfNotNull(
            "§e§l== 連帯保証人の追加 ==",
            "§f$target §bを連帯保証人としてリボに追加します",
            "§7- §f連帯保証人はあなたの借金の責任を一緒に負います",
            debt?.let { "§7- §f現在のあなたの残債: ${BalanceFormats.coloredYen(it)}" },
            "§7- §f返済は、足りない分を保証人の口座からも引き落とし",
            "§7- §f延滞すると保証人も借入・出金・送金が不可",
            "§7- §f保証人の残債はあなたのリボに合算（戻せません）",
            "§7- §f保証人もあなたのリボの枠で借りられます",
        )
    }

    /** 本垢が、確認待ちの依頼を取り消す。 */
    private suspend fun cancelInvite(player: Player, target: ResolvedPlayer) {
        val result = service.rejectLink(player.uniqueId, target.uuid)
        val contract = result.getOrNull()
        if (contract == null) {
            Messages.error(plugin, player, "依頼の取り消しに失敗しました: ${result.errorMessage()}")
            return
        }
        val lines = ChatLines().text("§a${target.name} への依頼を取り消しました")
        appendStatus(lines, player, contract)
        lines.send(plugin, player)
    }

    // ===== 追加される側: 確認して同意する・断る =====

    private suspend fun acceptWithConfirm(player: Player) {
        val contractResult = service.contract(player.uniqueId)
        val contract = contractResult.getOrNull()
        if (contract == null) {
            Messages.error(plugin, player, "状態の取得に失敗しました: ${contractResult.errorMessage()}")
            return
        }
        val invite = contract.outgoingRequest
        if (invite == null) {
            Messages.error(plugin, player, "リボへの追加の依頼は届いていません。")
            return
        }
        val ownerUuid = UUID.fromString(invite.ownerUuid)
        val owner = invite.ownerPlayer.ifBlank { invite.ownerUuid }

        if (!confirmed(player, ConfirmAction.ACCEPT, ownerUuid)) {
            val ownerDebt = service.get(ownerUuid).getOrNull()?.borrowAmount
            val lines = ChatLines()
                .text("§e§l== サブ垢・連帯保証人の確認 ==")
                .text("§f$owner §bがあなたの追加を依頼しています")
                .text("§c§l同意すると、相手の借金の責任を一緒に負います")
            ownerDebt?.let { lines.text("§7- §f相手のリボの残債: ${BalanceFormats.coloredYen(it)}") }
            lines
                .text("§7- §f返済は、足りない分をあなたの口座からも引き落とし")
                .text("§7- §f相手が延滞すると、あなたも借入・出金・送金が不可")
                .text("§7- §fあなたの残債は相手のリボに合算（戻せません）")
                .text("§7- §f参加中は、あなたが借りた分も相手のリボの残債")
                .text("§7- §fやめられるのは、残債が0円のときだけです")
                .row(
                    ChatLines.runButton("§a§l§n[同意して参加する]", "/mrevo link accept", "$owner の借金の責任を一緒に負うことに同意する"),
                    DECLINE_BUTTON,
                    ChatLines.label("§7←${CONFIRM_WINDOW_MS / 1000}秒以内"),
                )
                .send(plugin, player)
            return
        }

        // サーバーの API では、相手の同意 = 本垢による申請の承認にあたる。
        val result = service.approveLink(ownerUuid, player.uniqueId)
        if (result.isFailure) {
            Messages.error(plugin, player, "リボへの参加に失敗しました: ${result.errorMessage()}")
            return
        }
        val lines = ChatLines().text("§a$owner のリボに参加しました")
        service.contract(player.uniqueId).getOrNull()?.let { appendStatus(lines, player, it) }
        lines.send(plugin, player)
        notifyOwner(ownerUuid, "§a${player.name} がリボへの追加に同意しました")
    }

    private suspend fun decline(player: Player) {
        val inviter = service.contract(player.uniqueId).getOrNull()?.outgoingRequest
        val result = service.cancelLinkRequest(player.uniqueId)
        if (result.isFailure) {
            Messages.error(plugin, player, "依頼を断れませんでした: ${result.errorMessage()}")
            return
        }
        Messages.send(plugin, player, "§aリボへの追加の依頼を断りました")
        inviter?.let { notifyOwner(UUID.fromString(it.ownerUuid), "§e${player.name} がリボへの追加を断りました") }
    }

    private suspend fun leave(player: Player) {
        val result = service.leaveLink(player.uniqueId)
        val contract = result.getOrNull()
        if (contract == null) {
            Messages.error(plugin, player, "リボから抜けられませんでした: ${result.errorMessage()}")
            return
        }
        val lines = ChatLines().text("§aリボから抜けました。以後は自分のリボを使います")
        appendStatus(lines, player, contract)
        lines.send(plugin, player)
    }

    /** 本垢がこのサーバーにいれば知らせる。 */
    private fun notifyOwner(ownerUuid: UUID, message: String) {
        plugin.server.scheduler.runTask(plugin, Runnable {
            plugin.server.getPlayer(ownerUuid)?.let { Messages.send(it, message) }
        })
    }

    // ===== 共通 =====

    /** プレイヤー名を解決してから処理する。解決できなければ理由を伝える。 */
    private fun withTarget(player: Player, targetName: String, block: suspend (ResolvedPlayer) -> Unit) {
        scope.launch {
            val resolved = playerLookup.resolve(targetName)
            val target = resolved.getOrNull()
            if (target == null) {
                Messages.error(plugin, player, playerLookup.failureMessage(targetName, resolved))
                return@launch
            }
            block(target)
        }
    }

    /**
     * 確認つき操作の2回目かどうか。1回目（または内容が違う・期限切れ）なら確認待ちを記録して false を返す。
     * 説明を見せたあと、同じコマンド（ボタン）がもう一度実行されたときにだけ確定させるために使う。
     */
    private fun confirmed(player: Player, action: ConfirmAction, target: UUID): Boolean {
        val now = System.currentTimeMillis()
        val pending = confirmations[player.uniqueId]
        if (pending != null && pending.action == action && pending.target == target && now <= pending.expiresAt) {
            confirmations.remove(player.uniqueId)
            return true
        }
        confirmations[player.uniqueId] = PendingConfirm(action, target, now + CONFIRM_WINDOW_MS)
        return false
    }

    private fun onlinePlayerNames(): List<String> = Bukkit.getOnlinePlayers().map { it.name }.sorted()

    companion object {
        private const val CONFIRM_WINDOW_MS = 30_000L
        private val LINK_SUBCOMMANDS = listOf("accept", "decline", "cancel", "leave")

        /** リボを使うときの決まり。/mrevo の概要と借入の確認に出す。 */
        const val RULE_LINE = "§c※サブ垢がある場合は、サブ垢の登録が必須です"

        private val SUB_BUTTON = ChatLines.suggestButton(
            "§b§l§n[サブ垢を登録]", "/mrevo sub ", "自分のサブ垢をリボに登録する（クリック後、サブ垢の名前を入力）")
        private val GUARANTOR_BUTTON = ChatLines.suggestButton(
            "§b§l§n[連帯保証人を追加]", "/mrevo guarantor ", "連帯保証人をリボに追加する（クリック後、相手の名前を入力）")
        // /mrevo の概要では、4つのボタンを1行に収めるために短い表記を使う。
        private val GUARANTOR_SHORT_BUTTON = ChatLines.suggestButton(
            "§b§l§n[保証人を追加]", "/mrevo guarantor ", "連帯保証人をリボに追加する（クリック後、相手の名前を入力）")
        private val STATUS_BUTTON = ChatLines.runButton("§b§l§n[状態]", "/mrevo link", "サブ垢・連帯保証人の状態を表示する")
        private val HELP_BUTTON = ChatLines.runButton("§b§l§n[ヘルプ]", "/mrevo help", "コマンドの一覧を表示する")
        private val REVIEW_BUTTON = ChatLines.runButton("§a§l§n[内容を確認]", "/mrevo link accept", "依頼の内容を確認する（この時点ではまだ参加しません）")
        private val DECLINE_BUTTON = ChatLines.runButton("§c§l§n[断る]", "/mrevo link decline", "依頼を断る")
        private val LEAVE_BUTTON = ChatLines.runButton("§c§l§n[リボから抜ける]", "/mrevo link leave", "参加しているリボから抜ける（残債が0円のときだけ）")
    }
}
