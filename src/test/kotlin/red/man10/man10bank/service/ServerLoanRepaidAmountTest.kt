package red.man10.man10bank.service

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ServerLoanRepaidAmountTest {

    @Test
    @DisplayName("残債以下の金額を返したときは、指定した金額になる")
    fun withinDebt() {
        assertEquals(50_000.0, repaidAmount(50_000.0, debtBefore = 182_422.0, debtAfter = 132_422.0))
    }

    @Test
    @DisplayName("残債を超える金額を指定したときは、実際に返した残債の額になる")
    fun overDebt() {
        assertEquals(132_422.0, repaidAmount(200_000.0, debtBefore = 132_422.0, debtAfter = 0.0))
    }

    @Test
    @DisplayName("残債を取得できなかったときは、指定した金額をそのまま返す")
    fun unknownDebt() {
        assertEquals(200_000.0, repaidAmount(200_000.0, debtBefore = null, debtAfter = 0.0))
        assertEquals(200_000.0, repaidAmount(200_000.0, debtBefore = 132_422.0, debtAfter = null))
    }

    @Test
    @DisplayName("返済の前後で残債が増えていても、負の額にはしない")
    fun neverNegative() {
        assertEquals(0.0, repaidAmount(1_000.0, debtBefore = 10_000.0, debtAfter = 10_200.0))
    }
}
