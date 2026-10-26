package pl.rynasiewicz.mutationtesting.run

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** A test file's result in the tree, worst first. */
enum class TestStatus { RUNNING, FAILED, PASSED }

/**
 * Per-file results from `flutter test --file-reporter json:...` output, keyed by the entries of
 * [tests] the suites match. A file with no finished test is left out.
 */
fun parseTestReport(lines: List<String>, tests: List<String>): Map<String, TestStatus> {
    val suitePaths = mutableMapOf<Int, String>()
    val testSuites = mutableMapOf<Int, Int>()
    val results = mutableMapOf<String, TestStatus>()
    for (line in lines) {
        val event = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull() ?: continue
        when (event.string("type")) {
            "suite" -> event.getAsJsonObject("suite")?.let { suitePaths[it.get("id").asInt] = it.string("path") ?: "" }
            "testStart" -> event.getAsJsonObject("test")?.let { testSuites[it.get("id").asInt] = it.get("suiteID").asInt }
            "testDone" -> {
                val path = testSuites[event.get("testID").asInt]?.let(suitePaths::get) ?: continue
                val test = tests.firstOrNull { matches(path, it) } ?: continue
                val status = if (event.string("result") == "success") TestStatus.PASSED else TestStatus.FAILED
                if (results[test] != TestStatus.FAILED) results[test] = status
            }
        }
    }
    return results
}

/** A folder's status: the worst of its tests, or none while any test has none. */
fun aggregateStatus(statuses: List<TestStatus?>): TestStatus? = when {
    statuses.isEmpty() -> null
    TestStatus.RUNNING in statuses -> TestStatus.RUNNING
    TestStatus.FAILED in statuses -> TestStatus.FAILED
    null in statuses -> null
    else -> TestStatus.PASSED
}

private fun matches(suitePath: String, test: String): Boolean {
    val path = suitePath.replace('\\', '/')
    return path == test || path.endsWith("/$test")
}

private fun JsonObject.string(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString
