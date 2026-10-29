package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import pl.rynasiewicz.mutationtesting.controller.CancelToken
import java.io.OutputStream

/**
 * The run as the Run window sees it. [body] runs the controller on a pooled thread; Stop sets the
 * [CancelToken], so it takes the controller's cancel path (process tree killed, snapshot restored,
 * `cleanup` once), and termination is reported only after [body] returns. A throw from [body] exits non-zero.
 */
class MutationProcessHandler(private val body: (MutationProcessHandler, CancelToken) -> Unit) : ProcessHandler() {
    val cancel = CancelToken()

    override fun startNotify() {
        super.startNotify()
        ApplicationManager.getApplication().executeOnPooledThread {
            var failed = false
            try {
                body(this, cancel)
            } catch (e: Throwable) {
                failed = true
                LOG.warn("Mutation run failed", e)
            } finally {
                notifyProcessTerminated(if (cancel.cancelled || failed) 1 else 0)
            }
        }
    }

    /** Each call is whole lines, so tree messages never merge with partial output lines. */
    fun line(text: String) = notifyTextAvailable(text, ProcessOutputTypes.STDOUT)

    override fun destroyProcessImpl() = cancel.cancel()

    override fun detachProcessImpl() = cancel.cancel()

    override fun detachIsDefault() = false

    override fun getProcessInput(): OutputStream? = null

    private companion object {
        val LOG = logger<MutationProcessHandler>()
    }
}
