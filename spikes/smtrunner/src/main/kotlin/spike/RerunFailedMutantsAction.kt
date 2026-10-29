package spike

import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.ui.ComponentContainer

/** Reruns the failed nodes (Survived, NoCoverage) by mutant id, read from each node's metainfo. */
class RerunFailedMutantsAction(container: ComponentContainer) : AbstractRerunFailedTestsAction(container) {

    override fun getRunProfile(environment: ExecutionEnvironment): MyRunProfile? {
        val configuration = myConsoleProperties.configuration as? MutationConfiguration ?: return null
        val ids = getFailedTests(configuration.project)
            .filterIsInstance<SMTestProxy>().filter { it.isLeaf }.mapNotNull { it.metainfo }
        if (ids.isEmpty()) return null
        return object : MyRunProfile(configuration) {
            override fun getState(executor: Executor, env: ExecutionEnvironment): RunProfileState =
                configuration.createState(env, ids)
        }
    }
}
