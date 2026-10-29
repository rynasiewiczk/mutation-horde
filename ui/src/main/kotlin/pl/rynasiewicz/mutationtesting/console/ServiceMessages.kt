package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.testframework.sm.ServiceMessageBuilder
import pl.rynasiewicz.mutationtesting.config.Display

/** Turns converter events into whole console lines: service messages for the tree, plain text for the pane. */
object ServiceMessages {
    private const val NODE_ID = "nodeId"
    private const val PARENT = "parentNodeId"
    private const val LOCATION = "locationHint"
    private const val MESSAGE = "message"
    private const val OUT = "out"
    private const val ROOT_NAME = "Mutation run"
    private const val SERVICE_PREFIX = "##teamcity["

    fun lines(event: SmEvent): List<String> = when (event) {
        // A test printing a service message must not become a tree event.
        is SmEvent.Output -> listOf(if (event.text.startsWith(SERVICE_PREFIX)) " ${event.text}" else event.text)
        is SmEvent.TestCount -> listOf(ServiceMessageBuilder("testCount").addAttribute("count", event.count.toString()))
        is SmEvent.SuiteStarted -> listOf(
            ServiceMessageBuilder.testSuiteStarted(event.name).addAttribute(NODE_ID, event.nodeId)
                .addAttribute(PARENT, event.parentId).addAttribute(LOCATION, event.location),
        )
        is SmEvent.SuiteFinished -> listOf(ServiceMessageBuilder.testSuiteFinished(event.name).addAttribute(NODE_ID, event.nodeId))
        is SmEvent.TestStarted -> listOf(
            ServiceMessageBuilder.testStarted(event.name).addAttribute(NODE_ID, event.nodeId).addAttribute(PARENT, event.parentId)
                .addAttribute(LOCATION, event.location).addAttribute("metainfo", event.metainfo),
        )
        is SmEvent.TestFinished -> listOfNotNull(
            ServiceMessageBuilder.testStdOut(event.name).addAttribute(NODE_ID, event.nodeId).addAttribute(OUT, event.output),
            when (event.display) {
                Display.PASSED -> null
                Display.FAILED -> ServiceMessageBuilder.testFailed(event.name).addAttribute(NODE_ID, event.nodeId).addAttribute(MESSAGE, event.message)
                Display.IGNORED -> ServiceMessageBuilder.testIgnored(event.name).addAttribute(NODE_ID, event.nodeId).addAttribute(MESSAGE, event.message)
            },
            ServiceMessageBuilder.testFinished(event.name).addAttribute(NODE_ID, event.nodeId),
        )
        is SmEvent.TestOutput -> listOf(ServiceMessageBuilder.testStdOut(event.nodeId).addAttribute(NODE_ID, event.nodeId).addAttribute(OUT, event.text))
        is SmEvent.RootLabel -> listOf(ServiceMessageBuilder("rootName").addAttribute("name", "$ROOT_NAME (${event.text})"))
    }.map { "$it\n" }
}
