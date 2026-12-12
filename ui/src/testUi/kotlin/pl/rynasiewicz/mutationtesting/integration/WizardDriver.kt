package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.ui.components.elements.DialogUiComponent
import com.intellij.driver.sdk.ui.components.elements.button
import com.intellij.driver.sdk.ui.components.elements.dialog
import com.intellij.driver.sdk.ui.components.elements.table
import com.intellij.driver.sdk.ui.ui
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Drives Set Up Mutation Testing through its real dialog; every button is clicked with [click]. */

fun Driver.openWizardAndReadRows(): List<Map<Int, String>> {
    invokeAction("pl.rynasiewicz.mutationtesting.SetUpMutationTesting", now = false)
    val wizard = ui.dialog("//div[@title='Set Up Mutation Testing']")
    IdeScenario.eventually("the wizard dialog", 120.seconds) { wizard.present() }
    val table = wizard.table()
    IdeScenario.eventually("the workspace rows") { table.rowCount() > 0 }
    return table.content().values.toList()
}

fun Driver.finishWizard() {
    val wizard: DialogUiComponent = ui.dialog("//div[@title='Set Up Mutation Testing']")
    fun texts() = wizard.getAllTexts().map { it.text }
    repeat(6) {
        if (wizard.button("Finish").isEnabled()) {
            click(wizard.button("Finish"))
            return
        }
        val before = texts()
        IdeScenario.eventually("Next enabled", describe = { "texts: ${texts()}" }) { wizard.button("Next").isEnabled() }
        click(wizard.button("Next"))
        IdeScenario.eventually("the next wizard step", 120.seconds, describe = { "still: ${texts()} checked=${runCatching { wizard.table().getValueAt(0, 0) }} next=${wizard.button("Next").isEnabled()}" }) { texts() != before }
    }
    throw AssertionError("Finish never became enabled; texts: ${texts()}")
}

/** Opens the wizard, finishes it and returns the texts of the result dialog, which it then closes. */
fun Driver.completeWizard(): List<String> {
    val rows = openWizardAndReadRows()
    assertEquals(1, rows.size, "one workspace row for the JS and TS fixture (no overlapping rows): $rows")
    assertTrue(rows.single().values.any { it.contains("StrykerJS") }, "StrykerJS is proposed: $rows")
    finishWizard()
    val result = ui.dialog("//div[@title='Mutation Testing Setup']")
    IdeScenario.eventually("the setup result", 600.seconds) { result.present() }
    val texts = result.getAllTexts().map { it.text }
    click(result.button("Close"))
    return texts
}
