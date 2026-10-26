package pl.rynasiewicz.mutationtesting.settings

import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import java.nio.file.Files

/** Settings | Tools | Dart Mutation Testing. */
class MutationConfigurable(private val project: Project) : BoundConfigurable("Dart Mutation Testing") {
    private val app get() = MutationAppSettings.getInstance().state
    private val proj get() = MutationProjectSettings.getInstance(project).state

    override fun createPanel(): DialogPanel = panel {
        group("IDE") {
            row("Git Bash:") {
                textFieldWithBrowseButton(FileChooserDescriptorFactory.singleFile())
                    .align(AlignX.FILL)
                    .bindText(app::gitBashPath)
                    .validationOnInput { validateGitBash(it.text) { p -> Files.isRegularFile(p) }?.let(::error) }
            }
            row("dart_mutant:") {
                textField().align(AlignX.FILL).bindText(app::dartMutantPath)
                    .comment("A bare name is looked up on PATH")
                    .validationOnInput { validateDartMutant(it.text)?.let(::error) }
            }
            row("Plugin zip:") {
                textFieldWithBrowseButton(FileChooserDescriptorFactory.singleFile())
                    .align(AlignX.FILL)
                    .bindText(app::pluginZip)
                    .comment("Used by Update. Empty means the newest zip in <app root>/tool/mutation/ui/build/distributions.")
            }
        }
        group("Project") {
            row("App root:") {
                textFieldWithBrowseButton(FileChooserDescriptorFactory.singleDir())
                    .align(AlignX.FILL)
                    .bindText(proj::appRoot)
                    .comment("Empty means the project folder if it holds the run script, else <project>/mobile/app. Relative paths below resolve against it.")
            }
            row("Run script:") { textField().align(AlignX.FILL).bindText(proj::runScript) }
            row("Reports folder:") { textField().align(AlignX.FILL).bindText(proj::reportsDir) }
            row("History file:") { textField().align(AlignX.FILL).bindText(proj::historyFile) }
            row { checkBox("Recursive by default").bindSelected(proj::defaultRecursive) }
            row("Default sample:") {
                textField().bindText(proj::defaultSample)
                    .validationOnInput { validateSample(it.text)?.let(::error) }
            }
            row("Timeout (s):") {
                textField().bindText({ proj.timeoutSecs.toString() }, { proj.timeoutSecs = it.trim().toInt() })
                    .validationOnInput { validateTimeout(it.text)?.let(::error) }
                    .validationOnApply { validateTimeout(it.text)?.let(::error) }
            }
        }
        row {
            button("Reset to Defaults") {
                MutationAppSettings.getInstance().loadState(app.reset())
                MutationProjectSettings.getInstance(project).loadState(proj.reset())
                reset()
            }
        }
    }

    override fun apply() {
        super.apply()
        project.messageBus.syncPublisher(MutationSettingsListener.TOPIC).settingsChanged()
    }
}
