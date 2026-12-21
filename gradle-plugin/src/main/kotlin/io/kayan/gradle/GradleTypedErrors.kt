package io.kayan.gradle

import arrow.core.NonEmptyList
import io.kayan.ConfigDefinition
import io.kayan.ConfigError
import io.kayan.ConfigValueKind
import io.kayan.KayanError
import io.kayan.SchemaError
import org.gradle.api.GradleException

internal sealed interface KayanGradleError : KayanError {
    val cause: Throwable?

    fun message(): String

    fun toGradleException(): GradleException = GradleException(message(), cause)
}

internal sealed interface PluginConfigurationError : KayanGradleError {
    data class MissingRequiredProperty(val propertyName: String) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan requires `$propertyName` to be configured."
    }

    data class InvalidPackageName(val packageName: String) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan packageName '$packageName' must be a valid Kotlin package name."
    }

    data class InvalidClassName(val className: String) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan className '$className' must be a valid Kotlin identifier."
    }

    data object MissingSchemaEntries : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan requires at least one consumer-defined schema entry."
    }

    data object MissingRootKayanConfiguration : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan root inheritance requires the root project to apply the " +
            "`io.github.mohamadjaara.kayan` plugin and configure `kayanRoot { ... }`."
    }

    data object MissingRootSchemaEntries : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Kayan root inheritance requires `kayanRoot { schema { ... } }` to declare at least one schema entry."
    }

    data object MissingInheritedSchemaSelection : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Kayan root inheritance requires `schema { include(\"...\") }` or `schema { includeAll() }`."
    }

    data object RootSchemaInclusionRequiresInheritance : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Kayan schema inclusion requires `inheritFromRoot()` before calling `include(...)` or `includeAll()`."
    }

    data object RootSchemaIncludesNotSupported : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "`kayanRoot { schema { ... } }` defines shared schema entries and does not support `include(...)` " +
                "or `includeAll()`."
    }

    data object LocalSchemaEntriesNotSupportedWithRootInheritance : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan root inheritance does not support module-local schema entries. " +
            "Define new keys in `kayanRoot { schema { ... } }` and consume them with `include(...)`."
    }

    data class UnknownInheritedSchemaKey(val jsonKey: String, val suggestions: List<String>) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String {
            val suggestionMessage = suggestions
                .takeIf { it.isNotEmpty() }
                ?.joinToString(prefix = " Did you mean ", postfix = "?") { "'$it'" }
                .orEmpty()

            return "Kayan root inheritance could not find shared schema key '$jsonKey' in `kayanRoot`. " +
                "Use a key declared in `kayanRoot { schema { ... } }`.$suggestionMessage"
        }
    }

    data class InvalidInheritedSchemaEntry(val entryIndex: Int, val error: SchemaError) : PluginConfigurationError {
        override val cause: Throwable? = error.cause

        override fun message(): String =
            "Failed to deserialize inherited Kayan root schema entry #$entryIndex: ${error.message()}"
    }

    data class MissingConfigFile(val fileLabel: String, val path: String) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan $fileLabel config file does not exist: $path"
    }

    data object MissingKotlinPlugin : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "The `io.github.mohamadjaara.kayan` plugin requires one of: " +
            "`org.jetbrains.kotlin.multiplatform`, " +
            "`org.jetbrains.kotlin.jvm`, or " +
            "an Android plugin with Kotlin compilation support " +
            "(`com.android.application` or `com.android.library`)."
    }

    data class UnsupportedConventionalTarget(val targetName: String, val supportedTargets: List<String>) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Unsupported Kayan target '$targetName'. Use one of: " +
            supportedTargets.joinToString { "'$it'" } +
            ", or configure an explicit mapping with sourceSet(\"<sourceSet>\", \"$targetName\")."
    }

    data class BlankAndroidFlavorName(val index: Int) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan android flavor source generation requires non-blank flavor names. " +
            "Invalid entry at index $index."
    }

    data class BlankTargetSourceSetName(val index: Int, val fieldName: String, val configuredValue: String) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan target source generation requires non-blank Kotlin source set names. " +
            "Invalid entry at index $index for field '$fieldName' with configured value '$configuredValue'."
    }

    data class BlankTargetName(val index: Int, val fieldName: String, val configuredValue: String) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan target source generation requires non-blank target names. " +
            "Invalid entry at index $index for field '$fieldName' with configured value '$configuredValue'."
    }

    data class DuplicateTargetSourceSet(
        val sourceSetName: String,
        val firstTargetName: String,
        val duplicateTargetName: String,
    ) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Kayan target source generation maps source set '$sourceSetName' more than once: " +
                "'$firstTargetName' and '$duplicateTargetName'. A source set can only resolve one target."
    }

    data class InvalidRuntimeFlavorSelector(val targetName: String, val selector: String) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan runtime flavor for target '$targetName' has invalid selector " +
            "'$selector'. Use the fully qualified name of a String value, such as 'com.example.hostFlavor'."
    }

    data class UnknownRuntimeFlavorKey(
        val targetName: String,
        val selector: String,
        val jsonKey: String,
        val suggestions: List<String>,
        val option: String = "keys",
    ) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String {
            val suggestionMessage = suggestions
                .takeIf { it.isNotEmpty() }
                ?.joinToString(prefix = " Did you mean ", postfix = "?") { "'$it'" }
                .orEmpty()

            return "Kayan runtime flavor for target '$targetName' (selector '$selector') lists key '$jsonKey' " +
                "in $option, which is not declared in the schema.$suggestionMessage"
        }
    }

    data class DuplicateRuntimeFlavorEntry(
        val targetName: String,
        val selector: String,
        val option: String,
        val entry: String,
    ) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan runtime flavor for target '$targetName' (selector '$selector') " +
            "lists '$entry' more than once in $option."
    }

    data class BlankRuntimeFlavorEntry(val targetName: String, val selector: String, val option: String) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan runtime flavor for target '$targetName' (selector '$selector') " +
            "lists a blank entry in $option."
    }

    data class RuntimeFlavorKeyInBothLists(val targetName: String, val selector: String, val jsonKey: String) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan runtime flavor for target '$targetName' (selector '$selector') " +
            "lists key '$jsonKey' in both keys and buildTimeKeys. A key is either selected at runtime or kept " +
            "at build time."
    }

    data class UnknownRuntimeFlavorFlavor(
        val targetName: String,
        val selector: String,
        val flavorName: String,
        val configuredFlavors: List<String>,
    ) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan runtime flavor for target '$targetName' (selector '$selector') " +
            "lists flavor '$flavorName' in flavors, which is not configured. Configured flavors: " +
            configuredFlavors.joinToString { "'$it'" } + "."
    }

    data class RuntimeFlavorExcludesBuildFlavor(val targetName: String, val selector: String, val flavorName: String) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan runtime flavor for target '$targetName' (selector '$selector') " +
            "does not list the build flavor '$flavorName' in flavors. Its values are the runtime fallback, so it " +
            "must ship on this target."
    }

    data class UnclassifiedRuntimeFlavorKey(
        val targetName: String,
        val jsonKey: String,
        val renderedValuesByFlavor: List<Pair<String, String>>,
    ) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan key '$jsonKey' differs across flavors for target '$targetName' " +
            renderedValuesByFlavor.joinToString(prefix = "(", postfix = ")") { (flavor, value) -> "$flavor=$value" } +
            " but is not listed in runtimeFlavor keys or buildTimeKeys. List it in keys to select it at runtime " +
            "or in buildTimeKeys to keep the build flavor's value."
    }

    data class RuntimeFlavorRequiresTargetSourceGeneration(val selector: String) : PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String = "Kayan runtime flavor (selector '$selector') is only supported for " +
            "target source-set generation. Configure it on a mapping inside `targets { ... }`."
    }

    data class MissingKotlinSourceSet(val sourceSetName: String, val availableSourceSets: List<String>) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Kayan target source generation could not find Kotlin source set '$sourceSetName'. " +
                "Available source sets: ${availableSourceSets.joinToString { "'$it'" }}."
    }

    data class MissingAndroidProductFlavor(val flavorName: String, val availableFlavors: List<String>) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String {
            val availableMessage = if (availableFlavors.isEmpty()) {
                "No Android product flavors were found."
            } else {
                "Available product flavors: ${availableFlavors.joinToString { "'$it'" }}."
            }

            return "Kayan android flavor source generation could not find an Android product flavor named " +
                "'$flavorName'. $availableMessage"
        }
    }

    data class UnsupportedAndroidFlavorDimensions(val dimensions: List<String>, val configuredFlavors: List<String>) :
        PluginConfigurationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Kayan experimental android flavor source generation currently supports flavors from a single " +
                "Android flavor dimension. Configured flavors ${configuredFlavors.joinToString { "'$it'" }} " +
                "span multiple dimensions: ${dimensions.joinToString { "'$it'" }}."
    }

    data class UnsupportedAndroidVariantApi(val detail: String, override val cause: Throwable? = null) :
        PluginConfigurationError {
        override fun message(): String =
            "Kayan could not register Android generated sources through the Android Variant API. $detail"
    }
}

internal sealed interface GenerationError : KayanGradleError {
    data class SchemaBuildFailure(val errors: NonEmptyList<SchemaError>) : GenerationError {
        override val cause: Throwable? = errors.first().cause

        override fun message(): String = errors.joinToString(
            separator = "\n",
            prefix = "Failed to build Kayan schema:\n",
        ) { "- ${it.message()}" }
    }

    data class ConfigResolutionFailure(val error: ConfigError) : GenerationError {
        private val configValidationException = error.toConfigValidationException()

        override val cause: Throwable? = configValidationException

        override fun message(): String = "Failed to resolve Kayan config: ${configValidationException.message}"
    }

    data class MissingResolvedFlavor(val flavorName: String) : GenerationError {
        override val cause: Throwable? = null

        override fun message(): String = "Configured Kayan flavor '$flavorName' was not found in the resolved config."
    }

    data class MissingNonNullableTargetValue(
        val definition: ConfigDefinition,
        val flavorName: String,
        val targetNames: List<String>,
    ) : GenerationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Kayan target source generation could not declare key '${definition.jsonKey}' as non-null for " +
                "flavor '$flavorName' because it is missing or null for targets " +
                targetNames.joinToString { "'$it'" } +
                ". Provide a value for every generated target or mark the schema entry nullable."
    }

    data class NonNullableDeclarationResolvedToNull(val definition: ConfigDefinition, val flavorName: String? = null) :
        GenerationError {
        override val cause: Throwable? = null

        override fun message(): String = "Key '${definition.jsonKey}' resolved to null for target generation" +
            flavorName?.let { " in runtime flavor '$it'" }.orEmpty() +
            " but the generated declaration contract is non-null."
    }

    data class AdapterStepFailure(
        val definition: ConfigDefinition,
        val action: String,
        override val cause: Throwable,
    ) : GenerationError {
        override fun message(): String =
            "Failed to $action key '${definition.jsonKey}' with custom adapter '${definition.adapterClassName}': " +
                "${cause.message}"
    }

    data class BlankRenderedExpression(val definition: ConfigDefinition) : GenerationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Custom adapter '${definition.adapterClassName}' for key '${definition.jsonKey}' " +
                "returned a blank Kotlin expression."
    }

    data object NullRawValue : GenerationError {
        override val cause: Throwable? = null

        override fun message(): String = "Null config values do not have a raw adapter value."
    }

    data class ReflectiveMethodMissing(val className: String, val methodName: String) : GenerationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Custom adapter '$className' must define a '$methodName' method that accepts exactly one argument."
    }

    data class AdapterMethodInvocationFailure(
        val className: String,
        val methodName: String,
        override val cause: Throwable,
    ) : GenerationError {
        override fun message(): String =
            "Failed to invoke '$methodName' on custom adapter '$className': ${cause.message}"
    }

    data class AdapterReturnedNull(val className: String, val methodName: String) : GenerationError {
        override val cause: Throwable? = null

        override fun message(): String = "Custom adapter '$className' returned null from '$methodName'."
    }

    data class AdapterClassNotFound(val className: String) : GenerationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Failed to load custom adapter class '$className'. Ensure it is on the Gradle build classpath."
    }

    data class AdapterInstantiationFailure(val className: String, override val cause: Throwable) : GenerationError {
        override fun message(): String =
            "Custom adapter class '$className' must be a Kotlin object or expose a public zero-argument constructor."
    }

    data class MissingAdapterProperty(val className: String, val propertyName: String, override val cause: Throwable) :
        GenerationError {
        override fun message(): String = "Custom adapter '$className' must expose a '$propertyName' property or getter."
    }

    data class AdapterPropertyWrongType(val className: String, val propertyName: String, val expectedType: String) :
        GenerationError {
        override val cause: Throwable? = null

        override fun message(): String = "Custom adapter '$className' must expose '$propertyName' as a $expectedType."
    }

    data class AdapterPropertyReadFailure(
        val className: String,
        val propertyName: String,
        override val cause: Throwable,
    ) : GenerationError {
        override fun message(): String =
            "Failed to read '$propertyName' from custom adapter '$className': ${cause.message}"
    }

    data class InvalidAdapterRawKind(val className: String, val rawKind: String, override val cause: Throwable) :
        GenerationError {
        override fun message(): String =
            "Custom adapter '$className' exposes rawKind '$rawKind', which is not a valid ConfigValueKind."
    }

    data class AdapterRawKindMismatch(val definition: ConfigDefinition, val actualKind: ConfigValueKind) :
        GenerationError {
        override val cause: Throwable? = null

        override fun message(): String =
            "Custom adapter '${definition.adapterClassName}' for key '${definition.jsonKey}' declares raw kind " +
                "'$actualKind', but the schema expects '${definition.kind}'."
    }

    data class AdapterRenderReturnWrongType(val className: String) : GenerationError {
        override val cause: Throwable? = null

        override fun message(): String = "Custom adapter '$className' must return a String from renderKotlin."
    }

    data class DirectoryCreationFailure(val path: String) : GenerationError {
        override val cause: Throwable? = null

        override fun message(): String = "Failed to create directory: $path"
    }

    data class DirectoryCleanupFailure(val path: String, override val cause: Throwable?) : GenerationError {
        override fun message(): String = "Failed to clean directory: $path"
    }

    data class FileWriteFailure(val path: String, override val cause: Throwable) : GenerationError {
        override fun message(): String = "Failed to write file '$path': ${cause.message}"
    }

    data class FileReadFailure(val path: String, override val cause: Throwable) : GenerationError {
        override fun message(): String = "Failed to read file '$path': ${cause.message}"
    }

    data class SourceGenerationFailure(val targetName: String, override val cause: Throwable) : GenerationError {
        override fun message(): String = "Failed to generate $targetName: ${cause.message}"
    }
}

internal sealed interface BuildTimeAccessError : KayanGradleError {
    data class UnknownSchemaKey(val jsonKey: String, val suggestions: List<String>) : BuildTimeAccessError {
        override val cause: Throwable? = null

        override fun message(): String {
            val suggestionMessage = when (suggestions.size) {
                0 -> ""
                1 -> " Did you mean '${suggestions.single()}'?"
                else -> " Close matches: ${suggestions.joinToString { "'$it'" }}."
            }

            return "Key '$jsonKey' is not defined in the Kayan schema.$suggestionMessage"
        }
    }

    data class MissingResolvedBuildValue(val jsonKey: String) : BuildTimeAccessError {
        override val cause: Throwable? = null

        override fun message(): String = "Key '$jsonKey' was validated against the Kayan schema but was not resolved."
    }

    data class ValueKindMismatch(val jsonKey: String, val actualKind: ConfigValueKind, val requestedType: String) :
        BuildTimeAccessError {
        override val cause: Throwable? = null

        override fun message(): String = "Key '$jsonKey' is $actualKind, cannot access as $requestedType"
    }

    data class NullValueAccess(val jsonKey: String, val nullAccessorHint: String) : BuildTimeAccessError {
        override val cause: Throwable? = null

        override fun message(): String = "Key '$jsonKey' is null; use $nullAccessorHint instead"
    }

    data class DecodedValueTypeMismatch(val jsonKey: String, val requestedType: String, val actualType: String) :
        BuildTimeAccessError {
        override val cause: Throwable? = null

        override fun message(): String = "Key '$jsonKey' was decoded as $actualType, cannot access as $requestedType"
    }

    data class InvalidSerializedResolvedValuesJson(override val cause: Throwable) : BuildTimeAccessError {
        override fun message(): String = "Invalid serialized resolved values JSON."
    }

    data object InvalidSerializedResolvedValuesRoot : BuildTimeAccessError {
        override val cause: Throwable? = null

        override fun message(): String = "Serialized resolved values must be a JSON object."
    }

    data class ResolvedValueNotAnObject(val jsonKey: String) : BuildTimeAccessError {
        override val cause: Throwable? = null

        override fun message(): String = "Resolved value '$jsonKey' must be a JSON object."
    }

    data class MissingResolvedValueField(val jsonKey: String, val fieldName: String) : BuildTimeAccessError {
        override val cause: Throwable? = null

        override fun message(): String = "Resolved value '$jsonKey' is missing required field '$fieldName'."
    }

    data class UnsupportedResolvedValueKind(val jsonKey: String, val rawKind: String, override val cause: Throwable) :
        BuildTimeAccessError {
        override fun message(): String = "Resolved value '$jsonKey' has unsupported kind '$rawKind'."
    }

    data class InvalidResolvedValueEncoding(
        val jsonKey: String,
        val kind: ConfigValueKind,
        val expectedShape: String,
    ) : BuildTimeAccessError {
        override val cause: Throwable? = null

        override fun message(): String = "Resolved value '$jsonKey' for kind '$kind' must be encoded as $expectedShape."
    }

    data class InvalidResolvedValueEntry(val detail: String) : BuildTimeAccessError {
        override val cause: Throwable? = null

        override fun message(): String = detail
    }
}
