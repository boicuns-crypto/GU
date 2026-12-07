package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import kotlin.math.abs

/**
 * Formats integer/long values using spaces as thousands separators (e.g. `1 280`, `2 000`)
 * for calm, scannable telemetry and resolution tables.
 */
fun formatThousands(value: Long, separator: Char = ' '): String {
    val isNegative = value < 0L
    val digits = if (value == Long.MIN_VALUE) {
        "9223372036854775808"
    } else {
        abs(value).toString()
    }
    if (digits.length <= 3) {
        return if (isNegative) "-$digits" else digits
    }
    val sb = StringBuilder(digits.length + digits.length / 3 + 1)
    if (isNegative) sb.append('-')
    var count = 0
    val startIdx = if (isNegative) 1 else 0
    for (i in digits.length - 1 downTo 0) {
        sb.insert(startIdx, digits[i])
        count++
        if (count == 3 && i > 0) {
            sb.insert(startIdx, separator)
            count = 0
        }
    }
    return sb.toString()
}

fun formatThousands(value: Int, separator: Char = ' '): String =
    formatThousands(value.toLong(), separator)

fun formatDimensionsWithThousands(width: Int, height: Int): String =
    "${formatThousands(width)} × ${formatThousands(height)}"

/**
 * Builds an [AnnotatedString] where `0` digits inside numbers (excluding hex literals like `0x0001`)
 * are visually muted using [mutedZeroColor], keeping tabular numbers readable and calm.
 */
fun formatNumberWithMutedZeros(
    text: String,
    normalColor: Color,
    mutedZeroColor: Color
): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        // Keep hex prefixes & addresses like 0x0001 crisp in normalColor
        if (text[i] == '0' && i + 1 < text.length && (text[i + 1] == 'x' || text[i + 1] == 'X')) {
            val start = i
            i += 2
            while (i < text.length && text[i].isLetterOrDigit()) {
                i++
            }
            withStyle(SpanStyle(color = normalColor)) {
                append(text.substring(start, i))
            }
            continue
        }

        if (text[i] == '0') {
            val start = i
            while (i < text.length && text[i] == '0') {
                i++
            }
            withStyle(SpanStyle(color = mutedZeroColor)) {
                append(text.substring(start, i))
            }
        } else {
            val start = i
            while (i < text.length && text[i] != '0') {
                i++
            }
            withStyle(SpanStyle(color = normalColor)) {
                append(text.substring(start, i))
            }
        }
    }
}
