package pl.rynasiewicz.mutationtesting.config

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.jetbrains.jsonSchema.extension.JsonSchemaFileProvider
import com.jetbrains.jsonSchema.extension.JsonSchemaProviderFactory
import com.jetbrains.jsonSchema.extension.SchemaType
import pl.rynasiewicz.mutationtesting.MutationTerms

/** Completion, hover docs and inline errors in both config files, from the layer form of [ConfigSchema.RESOURCE]. */
class ConfigSchemaProviderFactory : JsonSchemaProviderFactory {
    override fun getProviders(project: Project): List<JsonSchemaFileProvider> = listOf(Provider)

    private object Provider : JsonSchemaFileProvider {
        private val schemaFile by lazy { LightVirtualFile("mutation-controller.layer.schema.json", ConfigSchema.layerSchemaText()) }

        override fun isAvailable(file: VirtualFile): Boolean = ConfigFiles.isConfigFile(file.name)

        override fun getName(): String = MutationTerms.FEATURE_NAME

        override fun getSchemaFile(): VirtualFile = schemaFile

        override fun getSchemaType(): SchemaType = SchemaType.embeddedSchema
    }

    companion object {
        const val SCHEMA_RESOURCE = ConfigSchema.RESOURCE
    }
}
