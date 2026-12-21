package io.kayan.gradle

import arrow.core.flatMap
import arrow.core.getOrElse
import io.kayan.ConfigDefinition
import io.kayan.ConfigSchema
import io.kayan.ConfigValue
import io.kayan.ConfigValueKind
import io.kayan.ResolvedConfigsByFlavor
import io.kayan.ResolvedFlavorConfig
import io.kayan.assertMessageContains
import org.gradle.api.GradleException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@OptIn(ExperimentalKayanGenerationApi::class)
class TargetSourceGenerationSupportTest {
    private val runtimeFlavorSchema = ConfigSchema(
        listOf(
            ConfigDefinition("search_enabled", "SEARCH_ENABLED", ConfigValueKind.BOOLEAN),
            ConfigDefinition(" padded ", "PADDED", ConfigValueKind.BOOLEAN),
        ),
    )

    @Test
    fun normalizesDistinctTargetSourceGenerations() {
        val generations = targetSourceGenerationsEither(
            listOf(
                KayanTargetSourceSetMapping(sourceSetName = " iosMain ", targetName = " ios "),
                KayanTargetSourceSetMapping(sourceSetName = "jvmMain", targetName = "desktop"),
                KayanTargetSourceSetMapping(sourceSetName = "iosMain", targetName = "ios"),
            ),
        ).getOrElse { throw it.toGradleException() }

        assertEquals(
            listOf("iosMain", "jvmMain"),
            generations.map(TargetSourceGeneration::sourceSetName),
        )
        assertEquals(
            listOf("ios", "desktop"),
            generations.map(TargetSourceGeneration::targetName),
        )
        assertEquals(
            listOf("generateKayanIosMainConfig", "generateKayanJvmMainConfig"),
            generations.map(TargetSourceGeneration::taskName),
        )
    }

    @Test
    fun rejectsBlankTargetSourceSetNamesWithEntryDetails() {
        val error = assertFailsWith<GradleException> {
            targetSourceGenerationsEither(
                listOf(
                    KayanTargetSourceSetMapping(sourceSetName = "   ", targetName = "ios"),
                ),
            ).getOrElse { throw it.toGradleException() }
        }

        assertMessageContains(
            error,
            "Kayan target source generation requires non-blank Kotlin source set names.",
            "index 0",
            "field 'sourceSetName'",
            "configured value '   '",
        )
    }

    @Test
    fun rejectsBlankTargetNamesWithEntryDetails() {
        val error = assertFailsWith<GradleException> {
            targetSourceGenerationsEither(
                listOf(
                    KayanTargetSourceSetMapping(sourceSetName = "iosMain", targetName = ""),
                ),
            ).getOrElse { throw it.toGradleException() }
        }

        assertMessageContains(
            error,
            "Kayan target source generation requires non-blank target names.",
            "index 0",
            "field 'targetName'",
            "configured value ''",
        )
    }

    @Test
    fun rejectsDuplicateSourceSetMappingsWithDifferentTargets() {
        val error = assertFailsWith<GradleException> {
            targetSourceGenerationsEither(
                listOf(
                    KayanTargetSourceSetMapping(sourceSetName = "iosMain", targetName = "ios"),
                    KayanTargetSourceSetMapping(sourceSetName = " iosMain ", targetName = "apple"),
                ),
            ).getOrElse { throw it.toGradleException() }
        }

        assertMessageContains(
            error,
            "source set 'iosMain'",
            "'ios'",
            "'apple'",
            "only resolve one target",
        )
    }

    @Test
    fun validatesConfiguredSourceSetNamesAgainstAvailableSourceSets() {
        val error = assertFailsWith<GradleException> {
            validateConfiguredSourceSetsEither(
                availableSourceSets = setOf("commonMain", "jvmMain"),
                configuredGenerations = listOf(
                    TargetSourceGeneration(
                        sourceSetName = "appleMain",
                        targetName = "apple",
                        taskName = "generateKayanAppleMainConfig",
                    ),
                ),
            ).getOrElse { throw it.toGradleException() }
        }

        assertMessageContains(
            error,
            "could not find Kotlin source set 'appleMain'",
            "'commonMain'",
            "'jvmMain'",
        )
    }

    @Test
    fun validatesRuntimeFlavorSelection() {
        val selection = runtimeFlavorSelectionEither(
            runtimeFlavor = KayanRuntimeFlavor(" sample.host.hostFlavor ", listOf(" search_enabled ", " padded ")),
            schema = runtimeFlavorSchema,
            targetName = "ios",
        ).getOrElse { throw it.toGradleException() }

        assertEquals(
            RuntimeFlavorSelection("sample.host.hostFlavor", runtimeFlavorSchema.entries.toSet()),
            selection,
        )
    }

    @Test
    fun rejectsInvalidRuntimeFlavorConfiguration() {
        assertRuntimeFlavorError(
            KayanRuntimeFlavor("sample.hostFlavor", listOf("search_enable")),
            "target 'ios'",
            "selector 'sample.hostFlavor'",
            "key 'search_enable'",
            "Did you mean 'search_enabled'?",
        )
        assertRuntimeFlavorError(
            KayanRuntimeFlavor("sample.hostFlavor", listOf("search_enabled", "search_enabled")),
            "lists 'search_enabled' more than once in keys",
        )
        assertRuntimeFlavorError(
            KayanRuntimeFlavor("sample.hostFlavor", emptyList(), buildTimeKeys = listOf("search_enable")),
            "key 'search_enable' in buildTimeKeys",
            "Did you mean 'search_enabled'?",
        )
        assertRuntimeFlavorError(
            KayanRuntimeFlavor("sample.hostFlavor", listOf("search_enabled"), buildTimeKeys = listOf("search_enabled")),
            "key 'search_enabled' in both keys and buildTimeKeys",
        )
        assertRuntimeFlavorError(
            KayanRuntimeFlavor("sample.hostFlavor", emptyList(), buildTimeKeys = listOf(" ")),
            "blank entry in buildTimeKeys",
        )
        assertRuntimeFlavorError(
            KayanRuntimeFlavor("sample.hostFlavor", emptyList(), flavors = listOf("prod", " prod")),
            "lists 'prod' more than once in flavors",
        )
        assertRuntimeFlavorError(
            KayanRuntimeFlavor("sample.hostFlavor", emptyList(), flavors = listOf("dev")),
            "target 'ios'",
            "does not list the build flavor 'prod' in flavors",
        )
        assertRuntimeFlavorError(KayanRuntimeFlavor(" ", listOf("search_enabled")), "invalid selector ' '")
        assertRuntimeFlavorError(KayanRuntimeFlavor("hostFlavor", emptyList()), "invalid selector 'hostFlavor'")
        assertRuntimeFlavorError(
            KayanRuntimeFlavor("sample.when.flavor", emptyList()),
            "invalid selector 'sample.when.flavor'",
        )
        assertRuntimeFlavorError(
            KayanRuntimeFlavor("sample.hostFlavor", listOf("search_enabled")),
            "only supported for target source-set generation",
            targetName = null,
        )
    }

    @Test
    fun checksThatEveryKeyDifferingAcrossShippedFlavorsIsClassified() {
        val (search, padded) = runtimeFlavorSchema.entries
        val longValue = ConfigValue.StringValue("x".repeat(100))
        val resolved = ResolvedConfigsByFlavor(
            listOf("prod" to false, "dev" to true, "fdroid" to true).associate { (name, enabled) ->
                name to ResolvedFlavorConfig(name, values = mapOf(search to ConfigValue.BooleanValue(enabled)))
            },
        )
        val configs = { runtimeFlavor: KayanRuntimeFlavor ->
            runtimeFlavorSelectionEither(runtimeFlavor, runtimeFlavorSchema, "ios", "prod")
                .flatMap { runtimeFlavorConfigsEither(it, resolved, runtimeFlavorSchema, "ios") }
        }

        assertEquals(
            listOf("dev", "prod"),
            configs(KayanRuntimeFlavor("a.flavor", listOf("search_enabled"), flavors = listOf("prod", "dev")))
                .getOrNull()?.map(ResolvedFlavorConfig::flavorName),
        )
        assertEquals(
            PluginConfigurationError.UnclassifiedRuntimeFlavorKey(
                targetName = "ios",
                jsonKey = "search_enabled",
                renderedValuesByFlavor = listOf("prod" to "false", "dev" to "true", "fdroid" to "true"),
            ),
            configs(KayanRuntimeFlavor("a.flavor", emptyList())).leftOrNull(),
        )
        assertEquals(
            listOf("prod"),
            configs(KayanRuntimeFlavor("a.flavor", emptyList(), flavors = listOf("prod")))
                .getOrNull()?.map(ResolvedFlavorConfig::flavorName),
        )
        assertEquals(
            "Kayan runtime flavor for target 'ios' (selector 'a.flavor') lists flavor 'beta' in flavors, " +
                "which is not configured. Configured flavors: 'prod', 'dev', 'fdroid'.",
            configs(KayanRuntimeFlavor("a.flavor", emptyList(), flavors = listOf("prod", "beta")))
                .leftOrNull()?.message(),
        )

        val longResolved = ResolvedConfigsByFlavor(
            mapOf(
                "prod" to ResolvedFlavorConfig("prod", values = mapOf(padded to longValue)),
                "dev" to ResolvedFlavorConfig("dev", values = emptyMap()),
            ),
        )
        val message = runtimeFlavorConfigsEither(
            RuntimeFlavorSelection("a.flavor", emptySet()),
            longResolved,
            runtimeFlavorSchema,
            "ios",
        ).leftOrNull()?.message()
        assertEquals(
            "Kayan key ' padded ' differs across flavors for target 'ios' " +
                "(prod=\"${"x".repeat(36)}..., dev=null) but is not listed in runtimeFlavor keys or buildTimeKeys. " +
                "List it in keys to select it at runtime or in buildTimeKeys to keep the build flavor's value.",
            message,
        )
    }

    private fun assertRuntimeFlavorError(
        runtimeFlavor: KayanRuntimeFlavor,
        vararg messageParts: String,
        targetName: String? = "ios",
    ) {
        val error = assertFailsWith<GradleException> {
            runtimeFlavorSelectionEither(runtimeFlavor, runtimeFlavorSchema, targetName, "prod")
                .getOrElse { throw it.toGradleException() }
        }

        assertMessageContains(error, *messageParts)
    }
}
