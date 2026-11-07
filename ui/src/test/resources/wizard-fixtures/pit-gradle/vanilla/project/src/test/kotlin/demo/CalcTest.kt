package demo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CalcTest {
    @Test
    fun adds() = assertEquals(3, add(1, 2))
}
