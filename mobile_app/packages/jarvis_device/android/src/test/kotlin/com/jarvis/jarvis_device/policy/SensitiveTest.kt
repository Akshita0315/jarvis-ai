package com.jarvis.jarvis_device.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveTest {
    @Test fun `codes are hidden in every format`() {
        for ((message, secret) in listOf(
            "Your OTP is 482913" to "482913",
            "482913 is your One-Time Password for login" to "482913",
            "482913 is your verification code. Do not share it." to "482913",
            "Use 4829 to verify your account" to "4829",
            "G-482913 is your Google verification code." to "482913",
            "<#> 482 913 is your code XyZ12abcDeF" to "482 913",
            "OTP:482-913" to "482-913",
            "Your code: 4 8 2 9 1 3" to "4 8 2 9 1 3",
            "O.T.P. 48291356 valid for 10 minutes" to "48291356",
            "o t p 482913" to "482913",
            "Dear customer, 482913 is the OTP for Rs 5000.00 at SHOP" to "482913",
            "ONE TIME PIN 4829" to "4829",
            "Your login code is X7K9P2" to "X7K9P2",
            "OTP482913" to "482913",
            "code is four eight two nine one three" to "four eight",
            "आपका ओटीपी 482913 है" to "482913",
            "आपका कोड ४८२९१३ है" to "४८२९१३",
            "Your OTP is ４８２９１３" to "４８２９１３",
            "Your OTP is 4\u200B8\u200B2\u200B9\u200B1\u200B3" to "482913",
            "OTP 4\uFE0F\u20E38\uFE0F\u20E32\uFE0F\u20E39\uFE0F\u20E3" to "4829",
            "OTP 4*8*2*9*1*3" to "4*8*2*9*1*3",
            "482913" to "482913",
            "482913 thanks" to "482913",
        )) {
            val redacted = Sensitive.redact(message)
            assertFalse("$message -> $redacted", secret in redacted)
            // Catches a match that hides only part of the code.
            assertTrue("$message -> $redacted", redacted.count(Char::isDigit) <= 6)
            assertFalse("$message -> $redacted", Regex("(?<!\\d)\\d{4,}").containsMatchIn(redacted.replace("5000", "")))
            assertTrue(message, Sensitive.HIDDEN in redacted)
        }
    }

    @Test fun `passwords, PINs, cards and accounts are hidden`() {
        for ((message, secret) in listOf(
            "The wifi password is Hunter2!" to "Hunter2!",
            "password: open-sesame" to "open-sesame",
            "my PIN is 42" to "42",
            "UPI PIN = 9876" to "9876",
            "cvv: 123" to "123",
            "Card 4111 1111 1111 1111 exp 12/29" to "1111",
            "pay to a/c 123456789012 today my friend please" to "123456789012",
            "account number 000123456789 at the main branch office" to "000123456789",
        )) {
            assertFalse(message, secret in Sensitive.redact(message))
            assertTrue(message, Sensitive.isIn(message))
        }
    }

    @Test fun `ordinary text is left alone`() {
        for (text in listOf(
            "red pandas", "call the bank", "meet at 18:30 on 24 December 2026", "India 1947 history",
            "restaurants near 110001", "error code 1603", "promo code SAVE2026", "zip code 90210",
            "call +91 98765 43210", "verify the report", "learn to code in Python 3",
            "pay rent of 15000", "reset my password", "how to change a password",
        )) {
            assertFalse(text, Sensitive.isIn(text))
        }
        val news = "Your parcel 48291356 arrives on Tuesday, 22 December"
        assertEquals(news, Sensitive.redact(news))
    }
}
