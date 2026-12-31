package dev.trafficlight.ledger.model

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

data class FormattedAmount(
    val value: String,
    val unit: String,
    val fullText: String,
    val spokenText: String,
) {
    companion object {
        val UNKNOWN = FormattedAmount("—", "", "未知", "未知")
    }
}

/** Deterministic binary-unit formatting shared by every presentation surface. */
object ByteFormatter {
    private val units = listOf("B", "KB", "MB", "GB", "TB", "PB")
    private val divisor = BigDecimal(1024)

    fun format(bytes: BigInteger?): FormattedAmount {
        if (bytes == null) return FormattedAmount.UNKNOWN
        if (bytes.signum() < 0) return FormattedAmount.UNKNOWN
        var scaled = BigDecimal(bytes)
        var unitIndex = 0
        while (scaled >= divisor && unitIndex < units.lastIndex) {
            scaled = scaled.divide(divisor, 8, RoundingMode.HALF_UP)
            unitIndex++
        }
        val unit = units[unitIndex]
        val value = if (unitIndex == 0) scaled.setScale(0, RoundingMode.HALF_UP).toPlainString()
        else scaled.setScale(1, RoundingMode.HALF_UP).toPlainString()
        val full = "$value $unit"
        val spoken = if (unitIndex == 0) "$value 字节" else "$value $unit"
        return FormattedAmount(value, unit, full, spoken)
    }
}
