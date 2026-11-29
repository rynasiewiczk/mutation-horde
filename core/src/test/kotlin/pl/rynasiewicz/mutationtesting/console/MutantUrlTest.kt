package pl.rynasiewicz.mutationtesting.console

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class MutantUrlTest {
    @ParameterizedTest
    @ValueSource(strings = ["lib/a.dart", "lib/with space/a b.dart", "lib/a:b.dart", "C:/x/a.dart"])
    fun `a key with spaces or colons round-trips with and without a position`(key: String) {
        val positioned = MutantUrl(key, 12, 7)
        assertEquals(positioned, MutantUrl.parse(positioned.toString().removePrefix(MutantUrl.SCHEME)))
        assertEquals(MutantUrl(key), MutantUrl.parse(MutantUrl(key).toString().removePrefix(MutantUrl.SCHEME)))
    }

    @Test
    fun `only a trailing line and column pair is a position`() {
        assertEquals(MutantUrl("lib/a:3.dart", 1, 2), MutantUrl.parse("lib/a:3.dart:1:2"))
    }
}
