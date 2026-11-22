package fx

inline fun twice(block: () -> Int): Int {
    return block() + block()
}

class Caller {
    fun inlined(): Int {
        // mutation-ignore next-line : inline call site
        return twice { 1 + 2 }
    }

    fun plain(a: Int, b: Int): Int {
        return a + b
    }
}

class Raw {
    fun text(n: Int): String {
        val s = """
            // mutation-ignore next-line : inside a raw string
            raw
        """
        return s + (n + 1)
    }
}
