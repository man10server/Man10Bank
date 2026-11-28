package red.man10.man10bank.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RateFormats のテスト")
class RateFormatsTest {

    @Test
    @DisplayName("小数の日利を % 表記にし、末尾の 0 は出さない")
    fun percentFormatsRate() {
        assertEquals("2%", RateFormats.percent(0.02))
        assertEquals("0.1%", RateFormats.percent(0.001))
        assertEquals("1.2346%", RateFormats.percent(0.012346))
        assertEquals("0%", RateFormats.percent(0.0))
        assertEquals("100%", RateFormats.percent(1.0))
    }

    @Test
    @DisplayName("% 表記の入力を小数の日利にする")
    fun parsePercentReadsPercent() {
        assertEquals(0.02, RateFormats.parsePercent("2%"))
        assertEquals(0.005, RateFormats.parsePercent("0.5%"))
        assertEquals(0.0, RateFormats.parsePercent("0%"))
        assertEquals(1.0, RateFormats.parsePercent("100%"))
    }

    @Test
    @DisplayName("% が無い入力、数値でない入力、範囲外の入力は受け付けない")
    fun parsePercentRejectsInvalidInput() {
        assertNull(RateFormats.parsePercent("2"))
        assertNull(RateFormats.parsePercent("0.02"))
        assertNull(RateFormats.parsePercent("abc%"))
        assertNull(RateFormats.parsePercent("%"))
        assertNull(RateFormats.parsePercent("-1%"))
        assertNull(RateFormats.parsePercent("100.1%"))
    }
}
