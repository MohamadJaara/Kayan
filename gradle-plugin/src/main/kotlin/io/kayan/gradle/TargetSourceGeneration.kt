@file:OptIn(ExperimentalKayanGenerationApi::class)

package io.kayan.gradle

import arrow.core.Either
import arrow.core.left
import arrow.core.raise.either
import arrow.core.right
import io.kayan.ConfigDefinition
import io.kayan.ConfigSchema
import io.kayan.closeKeyMatches
import io.kayan.isKotlinQualifiedName

internal data class TargetSourceGeneration(
    val sourceSetName: String,
    val targetName: String,
    val taskName: String,
    val runtimeFlavor: KayanRuntimeFlavor? = null,
)

internal data class RuntimeFlavorSelection(val selector: String, val definitions: Set<ConfigDefinition>)

internal fun targetSourceGenerationsEither(
    configuredMappings: List<KayanTargetSourceSetMapping>,
): Either<PluginConfigurationError, List<TargetSourceGeneration>> = either {
    val entriesBySourceSet = linkedMapOf<String, KayanTargetSourceSetMapping>()

    configuredMappings.forEachIndexed { index, mapping ->
        val configuredSourceSetName = mapping.sourceSetName
        val configuredTargetName = mapping.targetName
        val sourceSetName = configuredSourceSetName.trim()
        val targetName = configuredTargetName.trim()

        if (sourceSetName.isEmpty()) {
            raise(
                PluginConfigurationError.BlankTargetSourceSetName(
                    index = index,
                    fieldName = "sourceSetName",
                    configuredValue = configuredSourceSetName,
                ),
            )
        }
        if (targetName.isEmpty()) {
            raise(
                PluginConfigurationError.BlankTargetName(
                    index = index,
                    fieldName = "targetName",
                    configuredValue = configuredTargetName,
                ),
            )
        }

        val previousTarget = entriesBySourceSet[sourceSetName]?.targetName
        if (previousTarget != null && previousTarget != targetName) {
            raise(
                PluginConfigurationError.DuplicateTargetSourceSet(
                    sourceSetName = sourceSetName,
                    firstTargetName = previousTarget,
                    duplicateTargetName = targetName,
                ),
            )
        }

        entriesBySourceSet[sourceSetName] = mapping.copy(sourceSetName = sourceSetName, targetName = targetName)
    }

    entriesBySourceSet.values.map(::targetSourceGeneration)
}

internal fun targetSourceGeneration(mapping: KayanTargetSourceSetMapping): TargetSourceGeneration {
    val sourceSetName = mapping.sourceSetName.trim()
    return TargetSourceGeneration(
        sourceSetName = sourceSetName,
        targetName = mapping.targetName.trim(),
        taskName = "generateKayan${sourceSetName.asTaskNameSegment()}Config",
        runtimeFlavor = mapping.runtimeFlavor,
    )
}

internal fun runtimeFlavorSelectionEither(
    runtimeFlavor: KayanRuntimeFlavor,
    schema: ConfigSchema,
    targetName: String?,
): Either<PluginConfigurationError, RuntimeFlavorSelection> = either {
    val selector = runtimeFlavor.selector.trim()
    if (targetName == null) {
        raise(PluginConfigurationError.RuntimeFlavorRequiresTargetSourceGeneration(selector))
    }
    if ('.' !in selector || !isKotlinQualifiedName(selector)) {
        raise(PluginConfigurationError.InvalidRuntimeFlavorSelector(targetName, runtimeFlavor.selector))
    }

    val definitionsByKey = schema.entries.associateBy(ConfigDefinition::jsonKey)
    val definitions = linkedSetOf<ConfigDefinition>()
    runtimeFlavor.keys.forEach { configuredKey ->
        val jsonKey = configuredKey.takeIf(definitionsByKey::containsKey) ?: configuredKey.trim()
        val definition = definitionsByKey[jsonKey] ?: raise(
            PluginConfigurationError.UnknownRuntimeFlavorKey(
                targetName = targetName,
                selector = selector,
                jsonKey = jsonKey,
                suggestions = closeKeyMatches(jsonKey, definitionsByKey.keys.toList()),
            ),
        )
        if (!definitions.add(definition)) {
            raise(PluginConfigurationError.DuplicateRuntimeFlavorKey(targetName, selector, jsonKey))
        }
    }

    RuntimeFlavorSelection(selector = selector, definitions = definitions)
}

internal fun validateConfiguredSourceSetsEither(
    availableSourceSets: Set<String>,
    configuredGenerations: List<TargetSourceGeneration>,
): Either<PluginConfigurationError, Unit> {
    val missingSourceSet = configuredGenerations.firstOrNull { generation ->
        generation.sourceSetName !in availableSourceSets
    } ?: return Unit.right()

    return PluginConfigurationError.MissingKotlinSourceSet(
        sourceSetName = missingSourceSet.sourceSetName,
        availableSourceSets = availableSourceSets.sorted(),
    ).left()
}
