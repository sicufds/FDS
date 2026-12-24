package app.fds.core.isolation

/** Existing calculator grammar; pure computation, no Android or tool access. */
internal object ArithmeticKernel {
    fun evaluate(expr: String): Double {
        require(expr.length in 1..200)
        return Parser(expr.replace("×", "*").replace("÷", "/").replace("（", "(").replace("）", ")")).parse()
    }

    private class Parser(val s: String) {
        var i = 0
        fun parse(): Double {
            val v = expr()
            skip()
            if (i != s.length) throw IllegalArgumentException()
            return v
        }
        fun skip() { while (i < s.length && s[i] == ' ') i++ }
        fun eat(c: Char): Boolean { skip(); if (i < s.length && s[i] == c) { i++; return true }; return false }
        fun expr(): Double {
            var v = term()
            while (true) {
                v = if (eat('+')) v + term() else if (eat('-')) v - term() else return v
            }
        }
        fun term(): Double {
            var v = power()
            while (true) {
                v = if (eat('*')) v * power() else if (eat('/')) v / power() else if (eat('%')) v % power() else return v
            }
        }
        fun power(): Double {
            val b = unary()
            return if (eat('^')) Math.pow(b, power()) else b
        }
        fun unary(): Double = if (eat('-')) -unary() else if (eat('+')) unary() else atom()
        fun atom(): Double {
            skip()
            if (eat('(')) {
                val v = expr()
                if (!eat(')')) throw IllegalArgumentException()
                return v
            }
            if (s.startsWith("sqrt", i)) {
                i += 4
                if (!eat('(')) throw IllegalArgumentException()
                val v = expr()
                if (!eat(')')) throw IllegalArgumentException()
                return Math.sqrt(v)
            }
            val st = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (st == i) throw IllegalArgumentException()
            return s.substring(st, i).toDouble()
        }
    }
}
