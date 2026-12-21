package io.kayan.gradle

import arrow.core.Either
import arrow.core.getOrElse
import arrow.core.raise.either
import io.kayan.ConfigFormat
import io.kayan.KayanValidationMode
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.Serializable

/** A target's runtime flavor settings, flattened so they can be a serializable task input. */
internal data class RuntimeFlavorTarget(
    val targetName: String,
    val selector: String,
    val keys: List<String>,
    val buildTimeKeys: List<String>,
    val flavors: List<String>,
) : Serializable {
    @OptIn(ExperimentalKayanGenerationApi::class)
    constructor(targetName: String, runtimeFlavor: KayanRuntimeFlavor) : this(
        targetName = targetName,
        selector = runtimeFlavor.selector,
        keys = runtimeFlavor.keys.toList(),
        buildTimeKeys = runtimeFlavor.buildTimeKeys.toList(),
        flavors = runtimeFlavor.flavors.toList(),
    )

    @OptIn(ExperimentalKayanGenerationApi::class)
    fun toRuntimeFlavor(): KayanRuntimeFlavor = KayanRuntimeFlavor(selector, keys, buildTimeKeys, flavors)

    private companion object {
        private const val serialVersionUID: Long = 1
    }
}

@OptIn(ExperimentalKayanGenerationApi::class)
internal fun registerKayanConfigValidation(project: Project, extension: KayanExtension) {
    val sharedRoot = project.provider {
        project.extensions.findByType(KayanRootExtension::class.java)?.takeIf { root ->
            extension.serializedSchemaEntries().isEmpty() &&
                (root.schemaBuilder.hasLocalEntries() || root.schemaBuilder.hasRootIncludes())
        }
    }
    val validateTask = project.tasks.register("validateKayanConfig", ValidateKayanConfigTask::class.java) { task ->
        task.group = "verification"
        task.description = "Validates all Kayan config flavors and targets without generating artifacts."
        task.baseConfigFile.set(
            project.provider { sharedRoot.orNull?.baseConfigFile ?: extension.baseConfigFile }.flatMap { it },
        )
        task.customConfigFile.set(
            project.provider { sharedRoot.orNull?.customConfigFile ?: extension.customConfigFile }.flatMap { it },
        )
        task.configFormat.set(
            project.provider { sharedRoot.orNull?.configFormat ?: extension.configFormat }.flatMap { it },
        )
        task.validationMode.set(
            project.provider { sharedRoot.orNull?.validationMode ?: extension.validationMode }.flatMap { it },
        )
        task.schemaEntries.set(
            sharedRoot.map { it.serializedSchemaEntries() }
                .orElse(project.provider { extension.serializedSchemaEntries() }),
        )
        task.targetNames.set(
            project.provider { extension.targetSourceSetMappings().map(KayanTargetSourceSetMapping::targetName) },
        )
        task.flavor.set(extension.flavor)
        task.runtimeFlavorTargets.set(
            project.provider {
                extension.targetSourceSetMappings().mapNotNull { mapping ->
                    mapping.runtimeFlavor?.let { RuntimeFlavorTarget(mapping.targetName, it) }
                }
            },
        )
    }
    project.tasks.named { taskName -> taskName == "check" }.configureEach { task ->
        task.dependsOn(validateTask)
    }
}

@DisableCachingByDefault(because = "Validation has no outputs and must report its result on every invocation.")
internal abstract class ValidateKayanConfigTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val baseConfigFile: RegularFileProperty

    @get:Optional
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val customConfigFile: RegularFileProperty

    @get:Input
    public abstract val configFormat: Property<ConfigFormat>

    @get:Input
    public abstract val validationMode: Property<KayanValidationMode>

    @get:Input
    public abstract val schemaEntries: ListProperty<String>

    @get:Input
    public abstract val targetNames: ListProperty<String>

    @get:Optional
    @get:Input
    public abstract val flavor: Property<String>

    @get:Input
    public abstract val runtimeFlavorTargets: ListProperty<RuntimeFlavorTarget>

    @TaskAction
    public fun validate() {
        val summary = validateEither().getOrElse { throw it.toGradleException() }
        logger.lifecycle(summary)
    }

    private fun validateEither(): Either<KayanGradleError, String> = either {
        val schema = requireSchemaEither(schemaEntries.get()).bind()
        val baseFile = requireExistingFileEither(baseConfigFile.get().asFile, "base").bind()
        val customFile = customConfigFile.orNull?.asFile?.let { file ->
            requireExistingFileEither(file, "custom").bind()
        }
        validateConfigEither(
            schema = schema,
            baseFile = baseFile,
            customFile = customFile,
            configFormat = configFormat.get(),
            validationMode = validationMode.get(),
            configuredTargetNames = targetNames.get(),
            runtimeFlavorTargets = runtimeFlavorTargets.get(),
            buildFlavor = flavor.orNull,
        ).bind()
    }
}
