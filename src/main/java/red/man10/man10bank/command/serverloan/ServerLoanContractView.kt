package red.man10.man10bank.command.serverloan

import red.man10.man10bank.api.model.response.ServerLoanContract
import red.man10.man10bank.api.model.response.ServerLoanMember
import java.util.UUID

/**
 * リボを一緒に使っているプレイヤー（サブ垢・連帯保証人）の状態を、チャット表示用の行にする。
 * /mrevo link（本人向け）と /bankop serverloan info（運営向け）で共通に使う。
 *
 * 銀行サーバーは「サブ垢」と「連帯保証人」を区別して保存しないので、登録後は「サブ垢・連帯保証人」とまとめて表示する。
 * サーバーが持つ「承認待ち」は、「本垢が追加を依頼し、相手の確認を待っている」状態として扱う。
 */
object ServerLoanContractView {

    /** リボに、本垢以外のプレイヤー（サブ垢・連帯保証人）がいるかどうか。 */
    fun isShared(contract: ServerLoanContract): Boolean = contract.members.isNotEmpty()

    /** viewer が、他のプレイヤーのリボに参加しているかどうか。 */
    fun isMember(contract: ServerLoanContract, viewer: UUID): Boolean =
        !contract.ownerUuid.equals(viewer.toString(), ignoreCase = true)

    /** リボの本垢の名前。 */
    fun ownerName(contract: ServerLoanContract): String = name(contract.ownerPlayer, contract.ownerUuid)

    /** 参加しているサブ垢・連帯保証人の名前。 */
    fun memberNames(contract: ServerLoanContract): List<String> = contract.members.map(::name)

    /** 追加を依頼して、相手の確認を待っているプレイヤーの名前。 */
    fun pendingNames(contract: ServerLoanContract): List<String> = contract.pendingRequests.map(::name)

    /** viewer に届いている追加の依頼の、依頼元（本垢）の名前。届いていなければ null。 */
    fun inviterName(contract: ServerLoanContract): String? =
        contract.outgoingRequest?.let { name(it.ownerPlayer, it.ownerUuid) }

    /**
     * 状態の行。
     * @param viewer 表示対象のプレイヤー（この人から見た状態）。
     * @param viewerName 表示対象のプレイヤー名。
     * @param showPending 相手の確認待ちの依頼を行に含めるかどうか（取り消すボタンと並べて別に出す場合は false）。
     */
    fun lines(contract: ServerLoanContract, viewer: UUID, viewerName: String, showPending: Boolean = true): List<String> {
        val lines = mutableListOf<String>()
        val role = if (isMember(contract, viewer)) "§7（${viewerName} は参加中）" else "§7（本人）"
        lines += "§bリボの本垢: §f${ownerName(contract)} $role"

        if (contract.members.isEmpty()) {
            lines += "§bサブ垢・連帯保証人: §7なし"
        } else {
            lines += "§bサブ垢・連帯保証人:"
            contract.members.forEach { lines += "§7- §f${name(it)}${registeredBy(it)}" }
        }

        if (showPending && contract.pendingRequests.isNotEmpty()) {
            lines += "§e相手の確認待ち:"
            contract.pendingRequests.forEach { lines += "§7- §f${name(it)}" }
        }

        // 届いている依頼は、本人の画面ではボタンつきで別に出す。運営が見るときのためにここにも出す。
        if (showPending) {
            inviterName(contract)?.let { lines += "§e届いている依頼: §f$it §eのリボへの追加" }
        }
        return lines
    }

    /** 運営が登録した場合だけ、誰が登録したかを添える（本人たちの手続きで登録した場合は、参加者自身の名前が入っている）。 */
    private fun registeredBy(member: ServerLoanMember): String {
        val by = member.linkedBy
        return if (by.isBlank() || by.equals(member.player, ignoreCase = true)) "" else " §8(運営 $by が登録)"
    }

    private fun name(member: ServerLoanMember): String = name(member.player, member.uuid)

    /** 名簿に名前が無い場合は UUID を表示する。 */
    private fun name(player: String, uuid: String): String = player.ifBlank { uuid }
}
