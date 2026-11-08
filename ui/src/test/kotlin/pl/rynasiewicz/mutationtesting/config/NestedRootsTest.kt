package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NestedRootsTest {
    private fun ws(name: String, root: String) = Workspace(name = name, root = root)

    private fun nested(vararg ws: Workspace) =
        NestedRoots.assign(MutationConfig(configVersion = 1, protocolVersion = 1, workspaces = ws.toList())).workspaces!!.associate { it.name to it.nestedRoots }

    @Test
    fun `a workspace learns the roots nested in it, relative to its own root`() {
        assertEquals(
            mapOf("CalenDiary" to listOf("Clients/FlutterApp", "Clients/FlutterApp/sub"), "FlutterApp" to listOf("sub"), "deep" to emptyList()),
            nested(ws("CalenDiary", "."), ws("FlutterApp", "Clients/FlutterApp"), ws("deep", "Clients/FlutterApp/sub")),
        )
        assertEquals(listOf("sub"), nested(ws("a", "Clients/FlutterApp"), ws("b", "Clients/FlutterApp/sub"))["a"])
    }

    @Test
    fun `sibling roots sharing a prefix and equal roots are not nested`() {
        assertEquals(emptyList<String>(), nested(ws("app", "app"), ws("app2", "app2"))["app"])
        assertEquals(emptyList<String>(), nested(ws("a", "x"), ws("b", "x"))["a"])
    }
}
