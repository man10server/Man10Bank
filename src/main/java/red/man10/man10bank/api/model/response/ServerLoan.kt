package red.man10.man10bank.api.model.response

import kotlinx.serialization.Serializable

/**
 * プレイヤーが使っているリボ。
 * - borrowAmount: 残債。principal（元本）と interest（未払いの利息）の合計。
 * - dailyInterestRate: このリボの日利（0.02 = 2%）。借り始めたときの設定値で、完済するまで変わらない。
 * - delinquent: true のときは滞納中。未払いの利息が上限（元本の 2 倍）に達すると滞納になり、完済するまで続く。
 *   滞納中は利息が止まり、借入と出金ができず、銀行に入ったお金は毎日回収される。
 * - legacy: true のときは旧リボ（以前の仕組みで借りたまま残っている残債。利息なし・借入不可）。
 *   旧リボが残っているプレイヤーには、銀行サーバーが新しいリボの代わりに旧リボを返す。
 */
@Serializable
data class ServerLoan(
    val id: Int? = null,
    val player: String,
    val uuid: String,
    val lastPayDate: String? = null,
    val borrowAmount: Double? = null,
    val principal: Double? = null,
    val interest: Double? = null,
    val paymentAmount: Double? = null,
    val dailyInterestRate: Double? = null,
    val delinquent: Boolean = false,
    val legacy: Boolean = false,
)

@Serializable
data class ServerLoanLog(
    val id: Int? = null,
    val player: String,
    val uuid: String,
    val action: String,
    val amount: Double? = null,
    val date: String? = null,
)

/**
 * あるプレイヤーが使っているサーバーローンの契約と、共有（リンク）の状態。
 * - ownerUuid / ownerPlayer: 契約の本垢。誰の契約にも参加していなければ本人。
 * - members: この契約に参加しているアカウント（参加が古い順）。
 * - pendingRequests: この契約への参加申請のうち、本垢の承認を待っているもの。
 * - outgoingRequest: 本人が他のプレイヤーの契約へ出している、承認待ちの申請。
 */
@Serializable
data class ServerLoanContract(
    val ownerUuid: String,
    val ownerPlayer: String = "",
    val members: List<ServerLoanMember> = emptyList(),
    val pendingRequests: List<ServerLoanMember> = emptyList(),
    val outgoingRequest: ServerLoanLinkRequest? = null,
)

@Serializable
data class ServerLoanMember(
    val uuid: String,
    val player: String = "",
    val linkedBy: String = "",
    val requestedAt: String? = null,
    val approvedAt: String? = null,
)

@Serializable
data class ServerLoanLinkRequest(
    val ownerUuid: String,
    val ownerPlayer: String = "",
    val requestedAt: String? = null,
)

/**
 * /mrevo に表示する返済情報。
 * - nextPaymentAmount: 次回の定期返済で引き落とされる額の見込み。支払額(設定)と最低返済額の大きいほうで、残債を超えない。
 * - minimumPaymentAmount: 次回の定期返済の最低返済額の見込み（今の残債のまま返済日まで借り続けた場合に、その週に付く利息の 2 倍）。
 *   支払額(設定)は、これより少ない額にできない。旧リボには無いので 0。
 * - dailyInterestRate: このリボにかかっている日利。残債が無いときは、次に借りたときにかかる日利。
 * - currentDailyInterestRate: 今の設定の日利。新しく借り始めるリボにかかる。
 * - interestRateChanged: 借りた後に金利の設定が変わったかどうか。true の間は、完済するまで追加で借りられない。
 */
@Serializable
data class PaymentInfoResponse(
    val nextRepayDate: String,
    val dailyInterestPerDay: Double,
    val nextPaymentAmount: Double? = null,
    val minimumPaymentAmount: Double? = null,
    val dailyInterestRate: Double? = null,
    val currentDailyInterestRate: Double? = null,
    val interestRateChanged: Boolean = false,
)

/** 今の設定の日利を、残債があるリボに一括で適用した結果。updated は日利を書き換えたリボの数。 */
@Serializable
data class InterestRateApplyResponse(
    val updated: Int = 0,
)

/**
 * 新しいリボ全体の統計（運営用）。金額は、すべてのリボのログを最初から集計した累計。旧リボは含まない。
 * - borrowedPrincipal: 借入元金。プレイヤーが借りた額の合計。
 * - accruedInterest: 発生利息。日次の利息として付いた額の合計。
 * - repaidPrincipal / paidInterest: 返済のうち、元金に充てた額と、利息に充てた額の合計。
 * - principalRepaymentRate: 元金支払率（返済元金 ÷ 借入元金。0.25 = 25%）。借入が無ければ null。
 * - interestPaymentRate: 利息支払率（支払利息 ÷ 発生利息）。利息が付いていなければ null。
 * - adjustedPrincipal / adjustedInterest: 運営による残債の調整で増減した元金と利息（増は正、減は負）。借入・返済には含まれない。
 * - outstandingPrincipal / outstandingInterest: 今残っている元金と、未払いの利息。
 * - activeContracts: 残債があるリボの数。
 * - overdueContracts / overduePrincipal / overdueInterest: 延滞中のリボの数と、その元金の合計、未払いの利息の合計。
 *   滞納中のリボは含まない。
 * - delinquentContracts / delinquentPrincipal / delinquentInterest: 滞納中のリボの数と、その元金の合計、未払いの利息の合計。
 */
@Serializable
data class ServerLoanStatistics(
    val borrowedPrincipal: Double = 0.0,
    val accruedInterest: Double = 0.0,
    val repaidPrincipal: Double = 0.0,
    val paidInterest: Double = 0.0,
    val principalRepaymentRate: Double? = null,
    val interestPaymentRate: Double? = null,
    val adjustedPrincipal: Double = 0.0,
    val adjustedInterest: Double = 0.0,
    val outstandingPrincipal: Double = 0.0,
    val outstandingInterest: Double = 0.0,
    val activeContracts: Int = 0,
    val overdueContracts: Int = 0,
    val overduePrincipal: Double = 0.0,
    val overdueInterest: Double = 0.0,
    val delinquentContracts: Int = 0,
    val delinquentPrincipal: Double = 0.0,
    val delinquentInterest: Double = 0.0,
)

/**
 * 返済が滞っているリボの一覧（運営用）。どちらも残債が多い順。
 * - overdue: 延滞中（直近の定期返済が失敗のまま）のリボ。滞納中のリボは含まない。
 * - delinquent: 滞納中のリボ。
 */
@Serializable
data class ServerLoanArrears(
    val overdue: List<ServerLoanArrearsItem> = emptyList(),
    val delinquent: List<ServerLoanArrearsItem> = emptyList(),
)

/**
 * 返済が滞っているリボ 1 件。
 * - uuid / player: リボの本垢。
 * - principal / interest: 元金と、未払いの利息。borrowAmount はその合計。
 * - since: その状態が始まった日時。延滞は、定期返済に続けて失敗し始めた最初の失敗の日時。滞納は、滞納になった日時。
 */
@Serializable
data class ServerLoanArrearsItem(
    val uuid: String,
    val player: String = "",
    val principal: Double = 0.0,
    val interest: Double = 0.0,
    val borrowAmount: Double = 0.0,
    val since: String? = null,
)
