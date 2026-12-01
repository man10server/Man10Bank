package red.man10.man10bank.util

import red.man10.man10bank.api.error.ApiHttpException
import red.man10.man10bank.api.error.IndeterminateOutcomeException

/**
 * ErrorCode名（ApiHttpException.code / ProblemDetails.code）に対応する日本語文言を返す。
 * - 未知のコードや null の場合は null を返す（呼び出し側でフォールバックする）。
 * - 例: "InsufficientFunds" -> "残高が不足しています"
 */
fun localizedMessageForCode(code: String?): String? = when (code) {
    null -> null
    "ValidationError" -> "入力内容に誤りがあります"
    "PlayerNotFound" -> "対象プレイヤーが見つかりません"
    "NotFound" -> "対象が見つかりません"
    "Conflict" -> "処理が競合したため失敗しました"
    "UnexpectedError" -> "予期しないエラーが発生しました"

    "InsufficientFunds" -> "残高が不足しています"
    "LimitOutOfRange" -> "limitの値が範囲外です"
    "OffsetOutOfRange" -> "offsetの値が範囲外です"
    "ChequeNotFound" -> "小切手が見つかりません"
    "ChequeAlreadyUsed" -> "小切手は既に使用されています"
    "EstateNotFound" -> "資産が見つかりません"
    "EstateUpdated" -> "資産が更新されました"
    "EstateNoChange" -> "資産に変更はありません"
    "LoanNotFound" -> "ローンが見つかりません"
    "BorrowLimitExceeded" -> "借入上限を超えています"
    "LoanDelinquent" -> "滞納中のため、残債をすべて返すまで借りられません"
    "LegacyLoanOutstanding" -> "旧リボを完済するまで借りられません（一緒にリボを使っている人の旧リボも含みます）"
    "InterestRateChanged" -> "金利が変わったため、今の残債を完済するまで借りられません"
    "LoanHasNoDebt" -> "残債が無いため金利を設定できません（金利は借り始めたときに決まります）"
    "PaymentAmountBelowMinimum" -> "最低返済額より少ない支払額は設定できません"
    "NoRepaymentNeeded" -> "返済の必要はありません"
    "BeforePaybackDate" -> "返済期限前です"
    // リボのサブ垢・連帯保証人（サーバーの文言は「契約の共有」の用語なので、画面の用語に合わせて言い換える）
    "LinkInvalidTarget" -> "その相手は追加できません（自分自身か、参加済みの相手です）"
    "LinkAlreadyLinked" -> "ほかのリボに参加中か、確認待ちの依頼がある相手です"
    "LinkHasMembers" -> "サブ垢・連帯保証人がいる人は、ほかのリボに参加できません"
    "LinkBlockedByOverdue" -> "延滞中のリボがあるため追加できません"
    "LinkDebtRemaining" -> "リボに残債があるため抜けられません"
    "LinkRequestNotFound" -> "確認待ちの依頼が見つかりません"
    "LinkNotMember" -> "ほかのプレイヤーのリボには参加していません"
    "IdempotencyKeyMismatch" -> "同じ要求IDで内容の異なる要求は処理できません"
    else -> null
}

/**
 * 結果不確定(サーバーの応答を確認できなかった)時のプレイヤー向け文言。
 * - 処理が反映されている可能性があるため、再実行を促さず残高確認を促す。
 * - 照会IDは requestId の先頭8文字。完全な値はログに出力されている。
 */
fun indeterminateMessage(requestId: String): String =
    "サーバーからの応答を確認できませんでした。処理が反映されている可能性があるため、" +
        "残高を確認してから再度お試しください（照会ID: ${requestId.take(8)}）"

/**
 * Result からエラー文言を取り出すユーティリティ。
 * - ApiHttpException を保持する場合はまず ProblemDetails の code（ErrorCode名）で日本語化を試みる。
 * - code で解決できない場合は例外の `message`（=ProblemDetails.title 等）を返し、
 *   それも無い/空のときは `defaultMessage` を返す。
 */
fun <T> resultErrorMessage(result: Result<T>, defaultMessage: String = "不明なエラー"): String {
    val cause = result.exceptionOrNull()
    // 結果不確定は「失敗」と断定できないため専用文言にする
    if (cause is IndeterminateOutcomeException) {
        return indeterminateMessage(cause.requestId)
    }
    // ApiHttpException の場合は extensions.code を優先して種別判定する
    if (cause is ApiHttpException) {
        localizedMessageForCode(cause.code)?.let { return it }
    }
    val raw = cause?.message?.trim()
    if (raw.isNullOrBlank()) return defaultMessage
    // 既知の短縮英語メッセージを日本語へ正規化。
    // ErrorCode名と一致する文言は localizedMessageForCode に一元化しているのでまずそちらへ委譲し、
    // ここではコード名ではない定型英語メッセージだけを追加で扱う（対応表の二重管理を避ける）。
    localizedMessageForCode(raw)?.let { return it }
    val normalized = when (raw) {
        "One or more validation Errors occurred." -> "1つ以上の検証エラーが発生しました"
        else -> null
    }
    return normalized ?: raw
}

/**
 * Result の拡張関数版。`result.errorMessage()` で簡潔に取得できます。
 */
fun <T> Result<T>.errorMessage(defaultMessage: String = "不明なエラー"): String =
    resultErrorMessage(this, defaultMessage)
