package com.jarvis.jarvis_device.policy

import java.text.Normalizer

/**
 * Finds one-time codes, passwords, PINs and card or account numbers.
 *
 * No pattern can catch every format, so unclear cases count as sensitive.
 * Written without \w, \d and \b: they differ between Android and the PC tests.
 */
internal object Sensitive {
    const val HIDDEN = "[hidden]"

    /** For text JARVIS is about to use or send. */
    fun isIn(text: String) = normal(text).let { hide(it) != it }

    /**
     * For text from outside: notifications, screens, messages. Also hides a
     * code that arrives with almost no other words.
     */
    fun redact(text: String): String {
        val hidden = hide(normal(text))
        val words = WORD.findAll(hidden.replace(HIDDEN, " ")).count()
        return if (words <= 4) CODE.replace(hidden, HIDDEN) else hidden
    }

    /** Whether [text] is about a code or password. */
    fun mentionsCode(text: String) =
        HARMLESS.replace(normal(text), " ").let { KEYWORD.containsMatchIn(it) || NAMED.containsMatchIn(it) }

    /**
     * For text on a screen that is about a code, which may be split over
     * several boxes. Hides every number that could be part of one.
     */
    fun redactNearCode(text: String): String {
        var result = hide(normal(text))
        for (pattern in listOf(CODE, MIXED_CODE, SPOKEN_CODE, FEW_DIGITS)) {
            result = pattern.replace(result, HIDDEN)
        }
        return result
    }

    private fun hide(text: String): String {
        var result = SECRET.replace(text) { "${it.groupValues[1]} $HIDDEN" }
        result = ACCOUNT.replace(result) { "${it.groupValues[1]}$HIDDEN" }
        result = CARD.replace(result) { if (isCardNumber(it.value)) HIDDEN else it.value }
        if (KEYWORD.containsMatchIn(HARMLESS.replace(result, " "))) {
            for (pattern in listOf(CODE, MIXED_CODE, SPOKEN_CODE)) {
                result = pattern.replace(result, HIDDEN)
            }
        }
        return result
    }

    /** Undoes tricks such as full-width digits or invisible characters. */
    private fun normal(text: String) =
        INVISIBLE.replace(Normalizer.normalize(text, Normalizer.Form.NFKC), "")

    private fun isCardNumber(text: String): Boolean {
        val digits = text.filter(Char::isDigit).map(Character::getNumericValue).reversed()
        val sum = digits.withIndex().sumOf { (index, digit) ->
            if (index % 2 == 0) digit else (digit * 2).let { if (it > 9) it - 9 else it }
        }
        return digits.size in 13..19 && sum % 10 == 0
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private const val START = "(?<![\\p{L}\\p{N}])"
    private const val END = "(?![\\p{L}\\p{N}])"

    private val INVISIBLE = Regex("[\\p{Cf}\\uFE0F\\u20E3]")
    private val WORD = Regex("\\p{L}[\\p{L}\\p{M}]*")

    private val KEYWORD = regex(
        "$START(?:o[\\s.-]{0,2}t[\\s.-]{0,2}p|one[\\s-]*time|verif[a-z]*|authenticat[a-z]*" +
            "|pass\\s?codes?|codes?|token|m?pin|cvv|2fa|two[\\s-]?factor|2[\\s-]?step)(?!\\p{L})" +
            "|pincode|ओटीपी|कोड|सत्यापन|पिन",
    )

    // Phrases where "code" is not a secret. "PIN code" is left out on purpose.
    private val HARMLESS = regex(
        "$START(?:postal|zip|area|country|error|status|promo|coupon|discount|qr|bar|source|dress)" +
            "\\s?codes?$END",
    )

    /** 4 to 8 digits in any script, possibly split up: 123 456, 12-34, 1*2*3*4. */
    private val CODE = Regex("$START\\p{Nd}(?:[^\\p{L}\\p{N}]{0,2}\\p{Nd}){3,7}$END")

    /** A box with one or a few digits of a code, and nothing else. */
    private val FEW_DIGITS = Regex("^[^\\p{L}\\p{N}]*(?:\\p{Nd}[^\\p{L}\\p{N}]*){1,8}$")

    private val NAMED = regex("${START}pass\\s?(?:word|phrase)s?$END")

    /** Letters and digits together, such as X7K9P2 or OTP482913. */
    private val MIXED_CODE = regex("$START(?=[a-z]*[0-9])(?=[0-9]*[a-z])[a-z0-9]{4,12}$END")

    private const val DIGIT_WORD = "(?:zero|oh|one|two|three|four|five|six|seven|eight|nine" +
        "|double|triple|शून्य|एक|दो|तीन|चार|पांच|पाँच|छह|छः|सात|आठ|नौ)"
    private val SPOKEN_CODE = regex("$START$DIGIT_WORD(?:[\\s,.-]+$DIGIT_WORD){3,}(?!\\p{L})")

    private val SECRET = regex(
        "$START(pass\\s?word|pass\\s?phrase|passwd|pwd|m?pin|cvv|पासवर्ड|पिन)" +
            "\\s*(?:\\s(?:is|was|to)\\s|[:=]|-\\s)\\s*(?!\\[hidden)\\S+",
    )
    private val ACCOUNT = regex(
        "$START((?:a/?c|acct|account|card)[^\\p{Nd}]{0,20})\\p{Nd}{9,19}$END",
    )
    private val CARD = Regex("$START\\p{Nd}(?:[\\s-]?\\p{Nd}){12,18}$END")
}
