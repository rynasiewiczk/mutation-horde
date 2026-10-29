package pl.rynasiewicz.mutationtesting.config

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.pom.Navigatable

/** Opens the config file at this 1-based location; null when the file is gone. */
fun FileLocation.navigatable(project: Project): Navigatable? {
    val virtualFile = LocalFileSystem.getInstance().findFileByNioFile(file) ?: return null
    return OpenFileDescriptor(project, virtualFile, line - 1, column - 1)
}

fun Project.isTrustedForMutationRuns(): Boolean = TrustedProjects.isProjectTrusted(this)
