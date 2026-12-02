package red.man10.man10bank.service

import org.bukkit.entity.Player
import red.man10.man10bank.Man10Bank
import red.man10.man10bank.api.ServerLoanApiClient
import red.man10.man10bank.api.error.ApiHttpException
import red.man10.man10bank.api.model.request.ServerLoanBorrowBodyRequest
import red.man10.man10bank.api.model.response.ServerLoan
import red.man10.man10bank.api.model.response.ServerLoanArrears
import red.man10.man10bank.api.model.response.ServerLoanContract
import red.man10.man10bank.api.model.response.ServerLoanLog
import red.man10.man10bank.api.model.response.ServerLoanStatistics
import red.man10.man10bank.api.model.response.PaymentInfoResponse
import red.man10.man10bank.command.balance.BalanceRegistry
import red.man10.man10bank.util.BalanceFormats
import red.man10.man10bank.util.errorMessage
import red.man10.man10bank.util.DateFormats
import red.man10.man10bank.util.Messages
import java.util.UUID

/**
 * サーバーローン（リボ、/mrevo）のサービス。
 * 借入・返済・借入枠の計算などは銀行サーバーが行い、ここは API の呼び出しとプレイヤーへの結果の通知を受け持つ。
 *
 * 旧リボ（以前の仕組みで借りたまま残っている残債）があるプレイヤーには、銀行サーバーが同じ API で旧リボを返す
 * （[ServerLoan.legacy] が true）。返済や支払額の設定も、同じ呼び出しのまま旧リボに対して行われる。
 */
class ServerLoanService(
    private val plugin: Man10Bank,
    private val api: ServerLoanApiClient,
    private val featureToggles: FeatureToggleService,
) {

    /**
     * 残高表示プロバイダの登録（リボ関連）。
     * - リボの借入額
     * - 支払額
     * - 次の支払日
     * 以上3行を1つのProviderでまとめて表示します。
     */
    fun registerBalanceProvider() {
        // リボ情報はHTTP取得のみで context（Bukkit依存値）は不要。
        BalanceRegistry.register(id = "serverloan", order = 30) { target, _ ->
            val loan = get(target.uniqueId).getOrNull()
            val payInfo = paymentInfo(target.uniqueId).getOrNull()

            if (loan == null || loan.borrowAmount!! <= 0.0) {
                return@register ""
            }

            val borrowText = BalanceFormats.amount(loan.borrowAmount)
            // 滞納中は定期返済を行わないので、次回支払額と支払日の代わりに、回収されることを出す。
            if (loan.delinquent) {
                return@register "§b§lまんじゅうリボ(滞納中): §c§l${borrowText}円§r\n" +
                    "§c§l銀行に入ったお金は毎日回収されます§r"
            }
            val title = if (loan.legacy) "まんじゅうリボ(旧)" else "まんじゅうリボ"
            // 次回の定期返済で実際に引き落とされる額（支払額の設定と最低返済額の大きいほう）を出す。
            val paymentText = (payInfo?.nextPaymentAmount ?: loan.paymentAmount)?.let { BalanceFormats.amount(it) } ?: "未設定"
            val nextDateText = payInfo?.nextRepayDate?.let { DateFormats.toDate(it) } ?: "不明"

            "§b§l$title: §c§l${borrowText}円§r\n" +
            "§b§l次回支払額: §c§l${paymentText}円§r\n" +
            "§b§l次の支払日: §c§l${nextDateText}§r"
        }
    }

    /**
     * プレイヤーから取得
     */
    suspend fun get(player: Player): Result<ServerLoan> = get(player.uniqueId)

    /** UUID から取得（/bankop lookup などオフラインの対象にも使う）。 */
    suspend fun get(uuid: UUID): Result<ServerLoan> = api.get(uuid)

    /** 返済情報を UUID から取得。 */
    suspend fun paymentInfo(uuid: UUID): Result<PaymentInfoResponse> = api.paymentInfo(uuid)

    /**
     * 借入処理（プレイヤー指定）。
     * - 引数: プレイヤーと金額
     * - 戻り値: なし（メッセージ送信は本メソッド内で行う）
     */
    suspend fun borrow(player: Player, amount: Double) {
        if (!featureToggles.isEnabled(FeatureToggleService.Feature.SERVER_LOAN)) {
            Messages.error(plugin, player, "Man10リボは現在停止中です。")
            return
        }
        if (amount <= 0.0) {
            Messages.error(plugin, player, "金額が不正です。正の数を指定してください。")
            return
        }
        val result = api.borrow(player.uniqueId, ServerLoanBorrowBodyRequest(amount))
        if (result.isSuccess) {
            val loan = result.getOrNull()
            val paymentInfo = loan?.paymentAmount?.let { BalanceFormats.coloredYen(it) } ?: "未設定"
            Messages.send(plugin, player,
                "§a借入に成功しました。金額: ${BalanceFormats.coloredYen(amount)} §a支払額: $paymentInfo"
            )
        } else {
            val msg = result.errorMessage()
            Messages.error(plugin, player, "借入に失敗しました: $msg")
        }
    }

    /**
     * 返済処理（プレイヤー指定）。
     * - 引数: プレイヤーと金額
     * - 戻り値: なし（メッセージ送信は本メソッド内で行う）
     */
    suspend fun repay(player: Player, amount: Double) {
        if (!featureToggles.isEnabled(FeatureToggleService.Feature.SERVER_LOAN)) {
            Messages.error(plugin, player, "Man10リボは現在停止中です。")
            return
        }
        if (amount <= 0.0) {
            Messages.error(plugin, player, "金額が不正です。正の数を指定してください。")
            return
        }
        // 残債を超える分は返済されないので、実際に返した額を出すために、返済前の残債を控えておく。
        val debtBefore = api.get(player.uniqueId).getOrNull()?.borrowAmount
        val result = api.repay(player.uniqueId, amount)
        if (result.isSuccess) {
            val loan = result.getOrNull()
            val remainingInfo = loan?.borrowAmount?.let { BalanceFormats.coloredYen(it) } ?: "不明"
            val repaid = repaidAmount(amount, debtBefore, loan?.borrowAmount)
            Messages.send(plugin, player, "§a返済に成功しました。金額: ${BalanceFormats.coloredYen(repaid)} §a残額: $remainingInfo")
            if (loan != null && loan.legacy && (loan.borrowAmount ?: 0.0) <= 0.0) {
                Messages.send(plugin, player, "§a§l旧リボを完済しました。§a新しいリボを使えます")
            }
        } else {
            val msg = result.errorMessage()
            Messages.error(plugin, player, "返済に失敗しました: $msg")
        }
    }

    /**
     * 支払額の設定（プレイヤー指定）。
     * - 正の数のみ許容
     * - 次回の定期返済の最低返済額（見込み）より少ない額は、銀行サーバーが拒否する。そのときは最低返済額を添えて知らせる。
     */
    suspend fun setPaymentAmount(player: Player, paymentAmount: Double) {
        if (!featureToggles.isEnabled(FeatureToggleService.Feature.SERVER_LOAN)) {
            Messages.error(plugin, player, "Man10リボは現在停止中です。")
            return
        }
        if (paymentAmount <= 0.0) {
            Messages.error(plugin, player, "金額が不正です。正の数を指定してください。")
            return
        }
        val result = api.setPaymentAmount(player.uniqueId, paymentAmount)
        if (result.isSuccess) {
            val updated = result.getOrNull()
            val info = updated?.paymentAmount?.let { BalanceFormats.coloredYen(it) } ?: "未設定"
            Messages.send(plugin, player, "支払額を更新しました。支払額: $info")
        } else if ((result.exceptionOrNull() as? ApiHttpException)?.code == "PaymentAmountBelowMinimum") {
            val minimum = api.paymentInfo(player.uniqueId).getOrNull()?.minimumPaymentAmount
            val minimumText = minimum?.let { "（${BalanceFormats.coloredYen(it)}§c）" } ?: ""
            Messages.error(plugin, player, "最低返済額${minimumText}より少ない額は設定できません")
        } else {
            val msg = result.errorMessage()
            Messages.error(plugin, player, "支払額の更新に失敗しました: $msg")
        }
    }

    /**
     * 借入額の設定（管理者/運営用途）。
     * - amount は 0 円以上を許容
     * - 小数点以下は切り捨てて API へ送信
     * - 機能トグルの影響を受けない
     */
    suspend fun setBorrowAmount(uuid: UUID, amount: Double): Result<ServerLoan> {
        if (amount < 0.0) {
            return Result.failure(IllegalArgumentException("金額が不正です。0円以上を指定してください。"))
        }
        val normalized = amount.toLong().toDouble()
        return api.setBorrowAmount(uuid, normalized)
    }

    /** 運営用: uuid が使っているリボの日利を rate（0.02 = 2%）にする（機能トグルの影響を受けない）。 */
    suspend fun setInterestRate(uuid: UUID, rate: Double): Result<ServerLoan> = api.setInterestRate(uuid, rate)

    /** 運営用: 残債があるすべてのリボの日利を、今の設定の日利に書き換える（機能トグルの影響を受けない）。 */
    suspend fun applyInterestRate(): Result<Int> = api.applyInterestRate()

    /** 運営用: 新しいリボ全体の統計（機能トグルの影響を受けない）。 */
    suspend fun statistics(): Result<ServerLoanStatistics> = api.statistics()

    /** 運営用: 延滞中のリボと、滞納中のリボの一覧（機能トグルの影響を受けない）。 */
    suspend fun arrears(): Result<ServerLoanArrears> = api.arrears()

    /** 残債があり、延滞中または滞納中かどうか（出金や借入が止まっている状態）。 */
    suspend fun isOverdue(uuid: UUID): Result<Boolean> = api.isOverdue(uuid)

    /**
     * ログ取得（プレイヤー指定）。
     * - limit/offset によりページング可能
     */
    suspend fun logs(player: Player, limit: Int = 100, offset: Int = 0): Result<List<ServerLoanLog>> =
        api.logs(player.uniqueId, limit, offset)

    /**
     * 借入上限取得（プレイヤー指定）。
     */
    suspend fun borrowLimit(player: Player): Result<Double> = api.borrowLimit(player.uniqueId)

    /**
     * 支払情報取得（次回返済日/1日あたりの利息）。
     */
    suspend fun paymentInfo(player: Player): Result<PaymentInfoResponse> =
        api.paymentInfo(player.uniqueId)

    // ===== リボを一緒に使う手続き（サブ垢の登録・連帯保証人の追加） =====
    // 銀行サーバーの API は「参加する側が申請し、本垢が承認する」形。画面での使い方は ServerLoanLinkHandler を参照。

    /** リボが使える状態（機能トグルで停止していない）かどうか。 */
    fun isEnabled(): Boolean = featureToggles.isEnabled(FeatureToggleService.Feature.SERVER_LOAN)

    /** リボが停止中ならプレイヤーに知らせて false を返す。 */
    fun ensureEnabled(player: Player): Boolean {
        if (isEnabled()) return true
        Messages.error(plugin, player, "Man10リボは現在停止中です。")
        return false
    }

    /** uuid が使っている契約と、共有の状態（参加者・承認待ちの申請）。 */
    suspend fun contract(uuid: UUID): Result<ServerLoanContract> = api.contract(uuid)

    /** uuid が target の契約への参加を申請する。 */
    suspend fun requestLink(uuid: UUID, target: UUID): Result<ServerLoanContract> = api.requestLink(uuid, target)

    /** 本垢 uuid が、member からの参加申請を承認する。 */
    suspend fun approveLink(uuid: UUID, member: UUID): Result<ServerLoanContract> = api.approveLink(uuid, member)

    /** 本垢 uuid が、member からの参加申請を拒否する。 */
    suspend fun rejectLink(uuid: UUID, member: UUID): Result<ServerLoanContract> = api.rejectLink(uuid, member)

    /** uuid が、自分の出した参加申請を取り消す。 */
    suspend fun cancelLinkRequest(uuid: UUID): Result<ServerLoanContract> = api.cancelLinkRequest(uuid)

    /** uuid が、参加している契約から脱退する（契約に残債がある間は不可）。 */
    suspend fun leaveLink(uuid: UUID): Result<ServerLoanContract> = api.leaveLink(uuid)

    /** 運営用: uuid を owner の契約に申請・承認なしで参加させる（機能トグルの影響を受けない）。 */
    suspend fun forceLink(uuid: UUID, owner: UUID, operator: String, resetLimit: Boolean): Result<ServerLoanContract> =
        api.forceLink(uuid, owner, operator.take(OPERATOR_NAME_MAX_LENGTH), resetLimit)

    /** 運営用: uuid の参加（または承認待ちの申請）を取り消す（機能トグルの影響を受けない）。 */
    suspend fun forceUnlink(uuid: UUID, operator: String): Result<ServerLoanContract> =
        api.forceUnlink(uuid, operator.take(OPERATOR_NAME_MAX_LENGTH))

    private companion object {
        // 銀行サーバーが受け付ける操作者名の長さ（server_loan_member.linked_by）
        const val OPERATOR_NAME_MAX_LENGTH = 16
    }
}

/**
 * 手動返済で実際に返した額。
 * 残債を超える金額を指定しても、返済されるのは残債までなので、返済の前後の残債の差から求める。
 * 残債を取得できなかったときは、指定した金額をそのまま返す。
 */
internal fun repaidAmount(requested: Double, debtBefore: Double?, debtAfter: Double?): Double {
    if (debtBefore == null || debtAfter == null) return requested
    return (debtBefore - debtAfter).coerceIn(0.0, requested)
}
