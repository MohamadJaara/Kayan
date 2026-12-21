@file:OptIn(ExperimentalKayanGenerationApi::class)

package io.kayan.gradle

import arrow.core.Either
import arrow.core.left
import arrow.core.raise.Raise
import arrow.core.raise.either
import arrow.core.right
import io.kayan.ConfigDefinition
import io.kayan.ConfigSchema
import io.kayan.ConfigValue
import io.kayan.ResolvedConfigsByFlavor
import io.kayan.ResolvedFlavorConfig
import io.kayan.closeKeyMatches
import io.kayan.isKotlinQualifiedName

internal data class TargetSourceGeneration(
    val sourceSetName: String,
    val targetName: String,
    val taskName: String,
    val runtimeFlavor: KayanRuntimeFlavor? = null,
)

internal data class RuntimeFlavorSelection(
    val selector: String,
    val definitions: Set<ConfigDefinition>,
    val buildTimeDefinitions: Set<ConfigDefinition> = emptySet(),
    val flavors: Set<String> = emptySet(),
)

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
    buildFlavor: String? = null,
): Either<PluginConfigurationError, RuntimeFlavorSelection> = either {
    val selector = runtimeFlavor.selector.trim()
    if (targetName == null) {
        raise(PluginConfigurationError.RuntimeFlavorRequiresTargetSourceGeneration(selector))
    }
    if ('.' !in selector || !isKotlinQualifiedName(selector)) {
        raise(PluginConfigurationError.InvalidRuntimeFlavorSelector(targetName, runtimeFlavor.selector))
    }

    val context = RuntimeFlavorContext(targetName, selector)
    val definitions = schemaDefinitions(context, runtimeFlavor.keys, "keys", schema)
    val buildTimeDefinitions = schemaDefinitions(context, runtimeFlavor.buildTimeKeys, "buildTimeKeys", schema)
    definitions.firstOrNull(buildTimeDefinitions::contains)?.let { definition ->
        raise(PluginConfigurationError.RuntimeFlavorKeyInBothLists(targetName, selector, definition.jsonKey))
    }
    val flavors = distinctEntries(context, runtimeFlavor.flavors.map(String::trim), "flavors")
    if (buildFlavor != null && flavors.isNotEmpty() && buildFlavor !in flavors) {
        raise(PluginConfigurationError.RuntimeFlavorExcludesBuildFlavor(targetName, selector, buildFlavor))
    }

    RuntimeFlavorSelection(selector, definitions, buildTimeDefinitions, flavors)
}

/**
 * Returns the resolved configs of the flavors that ship on [targetName], sorted by name, after
 * checking that every key whose value differs across them is listed in keys or buildTimeKeys.
 */
internal fun runtimeFlavorConfigsEither(
    selection: RuntimeFlavorSelection,
    resolved: ResolvedConfigsByFlavor,
    schema: ConfigSchema,
    targetName: String,
): Either<PluginConfigurationError, List<ResolvedFlavorConfig>> = either {
    val configs = selection.flavors.ifEmpty { resolved.flavors.keys }.map { flavorName ->
        resolved.flavors[flavorName] ?: raise(
            PluginConfigurationError.UnknownRuntimeFlavorFlavor(
                targetName = targetName,
                selector = selection.selector,
                flavorName = flavorName,
                configuredFlavors = resolved.flavors.keys.toList(),
            ),
        )
    }
    val unclassified = schema.entries.firstOrNull { definition ->
        definition !in selection.definitions &&
            definition !in selection.buildTimeDefinitions &&
            configs.map { config -> config.values[definition].takeUnless { it is ConfigValue.NullValue } }
                .distinct().size > 1
    }
    if (unclassified != null) {
        raise(
            PluginConfigurationError.UnclassifiedRuntimeFlavorKey(
                targetName = targetName,
                jsonKey = unclassified.jsonKey,
                renderedValuesByFlavor = configs.map { config ->
                    config.flavorName to config.values[unclassified].renderCompact()
                },
            ),
        )
    }

    configs.sortedBy(ResolvedFlavorConfig::flavorName)
}

private data class RuntimeFlavorContext(val targetName: String, val selector: String)

private fun Raise<PluginConfigurationError>.schemaDefinitions(
    context: RuntimeFlavorContext,
    configuredKeys: List<String>,
    option: String,
    schema: ConfigSchema,
): Set<ConfigDefinition> {
    val definitionsByKey = schema.entries.associateBy(ConfigDefinition::jsonKey)
    val jsonKeys = configuredKeys.map { key -> key.takeIf(definitionsByKey::containsKey) ?: key.trim() }
    return distinctEntries(context, jsonKeys, option).mapTo(linkedSetOf()) { jsonKey ->
        definitionsByKey[jsonKey] ?: raise(
            PluginConfigurationError.UnknownRuntimeFlavorKey(
                targetName = context.targetName,
                selector = context.selector,
                jsonKey = jsonKey,
                suggestions = closeKeyMatches(jsonKey, definitionsByKey.keys.toList()),
                option = option,
            ),
        )
    }
}

private fun Raise<PluginConfigurationError>.distinctEntries(
    context: RuntimeFlavorContext,
    entries: List<String>,
    option: String,
): Set<String> {
    val distinct = linkedSetOf<String>()
    entries.forEach { entry ->
        if (entry.isBlank()) {
            raise(PluginConfigurationError.BlankRuntimeFlavorEntry(context.targetName, context.selector, option))
        }
        if (!distinct.add(entry)) {
            raise(
                PluginConfigurationError.DuplicateRuntimeFlavorEntry(
                    targetName = context.targetName,
                    selector = context.selector,
                    option = option,
                    entry = entry,
                ),
            )
        }
    }
    return distinct
}

// Values can be long strings or maps; the message only needs enough to tell flavors apart.
private fun ConfigValue?.renderCompact(): String = toJsonElement().toString().let { rendered ->
    if (rendered.length <= MAX_RENDERED_VALUE_LENGTH) {
        rendered
    } else {
        rendered.take(MAX_RENDERED_VALUE_LENGTH - ELLIPSIS.length) + ELLIPSIS
    }
}

private const val MAX_RENDERED_VALUE_LENGTH = 40
private const val ELLIPSIS = "..."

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
