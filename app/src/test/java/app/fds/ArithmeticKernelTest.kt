package app.fds

import app.fds.core.isolation.ArithmeticKernel
import org.junit.Assert.*
import org.junit.Test

class ArithmeticKernelTest {
    @Test fun existingGrammarAndPrecedence() {
        val examples = mapOf("2+3*4" to 14.0, "2^3^2" to 512.0,
            "sqrt(81)%4" to 1.0, "（2+1）×2" to 6.0, "8÷2" to 4.0,
            "-2^2" to 4.0, "1.5+2.25" to 3.75)
        for ((expr, expected) in examples)
            assertEquals(expr, expected, ArithmeticKernel.evaluate(expr), 0.0)
    }

    @Test fun boundedInputAndInvalidGrammar() {
        for (expr in listOf("", "1".repeat(201), "1+2x", "sqrt(2", "1..2")) {
            try { ArithmeticKernel.evaluate(expr); fail("invalid expression accepted") }
            catch (_: IllegalArgumentException) { }
        }
        assertTrue(ArithmeticKernel.evaluate("1/0").isInfinite())
    }
}
