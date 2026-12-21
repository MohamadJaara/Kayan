package io.kayan.gradle

import org.gradle.api.Action
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import javax.inject.Inject

/** Immutable snapshot of one configured target-source-set mapping. */
@ExperimentalKayanGenerationApi
public data class KayanTargetSourceSetMapping(
    /** Kotlin source set that should receive generated target-specific config. */
    public val sourceSetName: String,
    /** Kayan target name used to resolve target overlays for [sourceSetName]. */
    public val targetName: String,
    /** Optional runtime flavor selection for listed keys of this mapping. */
    public val runtimeFlavor: KayanRuntimeFlavor? = null,
)

/**
 * Runtime flavor selection for one target mapping.
 *
 * Each listed key is generated as a `when` over [selector] with one branch per
 * flavor in [flavors] whose value differs from the build flavor, falling back to
 * the build flavor's value. Every other key whose value differs across [flavors]
 * must be listed in [buildTimeKeys], or generation and validation fail.
 */
@ExperimentalKayanGenerationApi
public data class KayanRuntimeFlavor @JvmOverloads constructor(
    /** Fully qualified name of a `String` or `String?` value visible in the mapped source set. */
    public val selector: String,
    /** Schema JSON keys whose generated `actual` values are selected at runtime. */
    public val keys: List<String>,
    /** Schema JSON keys that may differ across [flavors] but intentionally keep the build flavor's value. */
    public val buildTimeKeys: List<String> = emptyList(),
    /** Flavors that ship on this target. Empty means every configured flavor. */
    public val flavors: List<String> = emptyList(),
)

/** Mutable entry used inside `kayan { targetSourceSets { ... } }`. */
@ExperimentalKayanGenerationApi
public abstract class KayanTargetSourceSetSpec {
    /** Kotlin source set that should receive generated target-specific config. */
    public abstract val sourceSetName: Property<String>

    /** Kayan target name that should resolve target overlays for this source set. */
    public abstract val targetName: Property<String>

    internal var runtimeFlavor: KayanRuntimeFlavor? = null
        private set

    /**
     * Selects the values of [keys] at runtime from the flavor name returned by [selector].
     *
     * [selector] is the fully qualified name of a `String` or `String?` value visible in
     * this source set. Unknown or missing flavors fall back to the configured build flavor.
     * Every flavor's value for [keys] is embedded in the binary, so list only non-sensitive keys.
     *
     * Any other key whose value differs across [flavors] must be listed in [buildTimeKeys],
     * which keep the build flavor's value. [flavors] are the flavors that ship on this target;
     * empty means every configured flavor.
     */
    @JvmOverloads
    public fun runtimeFlavor(
        selector: String,
        keys: List<String>,
        buildTimeKeys: List<String> = emptyList(),
        flavors: List<String> = emptyList(),
    ) {
        runtimeFlavor = KayanRuntimeFlavor(selector, keys.toList(), buildTimeKeys.toList(), flavors.toList())
    }
}

/**
 * Configures target-specific KMP source generation.
 *
 * Each configured source set gets its own `actual object` generated with values
 * resolved for the mapped target, while `commonMain` receives the matching
 * `expect object`.
 */
@ExperimentalKayanGenerationApi
@Suppress("TooManyFunctions")
public abstract class KayanTargetSourceSetContainer {
    internal val entries: MutableList<KayanTargetSourceSetSpec> = mutableListOf()
    private val entryListeners: MutableList<(KayanTargetSourceSetMapping) -> Unit> = mutableListOf()

    @get:Inject
    internal abstract val objects: ObjectFactory

    /** Adds a target-specific mapping from [sourceSetName] to [targetName]. */
    public fun sourceSet(sourceSetName: String, targetName: String) {
        val entry = objects.newInstance(KayanTargetSourceSetSpec::class.java).apply {
            this.sourceSetName.set(sourceSetName)
            this.targetName.set(targetName)
        }
        addEntry(entry)
    }

    /** Adds a mapping from [sourceSetName] to [targetName] and configures it with a Gradle [Action]. */
    public fun sourceSet(sourceSetName: String, targetName: String, action: Action<in KayanTargetSourceSetSpec>) {
        sourceSet { entry ->
            entry.sourceSetName.set(sourceSetName)
            entry.targetName.set(targetName)
            action.execute(entry)
        }
    }

    /** Configures one target mapping entry with a Gradle [Action]. */
    public fun sourceSet(action: Action<in KayanTargetSourceSetSpec>) {
        val entry = objects.newInstance(KayanTargetSourceSetSpec::class.java)
        action.execute(entry)
        addEntry(entry)
    }

    /**
     * Adds a conventional mapping for [targetName].
     *
     * Supported values are `android`, `ios`, `jvm`, `js`, and `wasmJs`.
     */
    public fun target(targetName: String) {
        val trimmedTargetName = targetName.trim()
        val sourceSetName = conventionalSourceSets[trimmedTargetName] ?: throw
            PluginConfigurationError.UnsupportedConventionalTarget(
                targetName = trimmedTargetName,
                supportedTargets = conventionalSourceSets.keys.toList(),
            ).toGradleException()

        sourceSet(
            sourceSetName = sourceSetName,
            targetName = trimmedTargetName,
        )
    }

    /** Adds conventional mappings for all [targetNames]. */
    public fun targets(vararg targetNames: String) {
        targetNames.forEach(::target)
    }

    /** Maps the conventional Android source set to [targetName]. */
    public fun android(targetName: String = "android") {
        sourceSet(sourceSetName = "androidMain", targetName = targetName)
    }

    /** Maps the conventional Android source set to [targetName] and configures it with a Gradle [Action]. */
    public fun android(targetName: String = "android", action: Action<in KayanTargetSourceSetSpec>) {
        sourceSet(sourceSetName = "androidMain", targetName = targetName, action = action)
    }

    /** Maps the conventional iOS source set to [targetName]. */
    public fun ios(targetName: String = "ios") {
        sourceSet(sourceSetName = "iosMain", targetName = targetName)
    }

    /** Maps the conventional iOS source set to [targetName] and configures it with a Gradle [Action]. */
    public fun ios(targetName: String = "ios", action: Action<in KayanTargetSourceSetSpec>) {
        sourceSet(sourceSetName = "iosMain", targetName = targetName, action = action)
    }

    /** Maps the conventional JVM source set to [targetName]. */
    public fun jvm(targetName: String = "jvm") {
        sourceSet(sourceSetName = "jvmMain", targetName = targetName)
    }

    /** Maps the conventional JVM source set to [targetName] and configures it with a Gradle [Action]. */
    public fun jvm(targetName: String = "jvm", action: Action<in KayanTargetSourceSetSpec>) {
        sourceSet(sourceSetName = "jvmMain", targetName = targetName, action = action)
    }

    /** Maps the conventional JS source set to [targetName]. */
    public fun js(targetName: String = "js") {
        sourceSet(sourceSetName = "jsMain", targetName = targetName)
    }

    /** Maps the conventional JS source set to [targetName] and configures it with a Gradle [Action]. */
    public fun js(targetName: String = "js", action: Action<in KayanTargetSourceSetSpec>) {
        sourceSet(sourceSetName = "jsMain", targetName = targetName, action = action)
    }

    /** Maps the conventional Wasm JS source set to [targetName]. */
    public fun wasmJs(targetName: String = "wasmJs") {
        sourceSet(sourceSetName = "wasmJsMain", targetName = targetName)
    }

    /** Maps the conventional Wasm JS source set to [targetName] and configures it with a Gradle [Action]. */
    public fun wasmJs(targetName: String = "wasmJs", action: Action<in KayanTargetSourceSetSpec>) {
        sourceSet(sourceSetName = "wasmJsMain", targetName = targetName, action = action)
    }

    private fun requireValidEntry(entry: KayanTargetSourceSetSpec): KayanTargetSourceSetSpec {
        val configuredSourceSetName = entry.sourceSetName.orNull
        val configuredTargetName = entry.targetName.orNull

        require(!configuredSourceSetName.isNullOrBlank() && !configuredTargetName.isNullOrBlank()) {
            "Invalid Kayan target source set mapping: " +
                "sourceSetName=${configuredSourceSetName?.let { "'$it'" } ?: "<unset>"}, " +
                "targetName=${configuredTargetName?.let { "'$it'" } ?: "<unset>"}. " +
                "Both sourceSetName and targetName must be configured with non-blank values."
        }

        return entry
    }

    internal fun whenEntryAdded(action: (KayanTargetSourceSetMapping) -> Unit) {
        entryListeners += action
        entries.map(KayanTargetSourceSetSpec::toMapping).forEach(action)
    }

    private fun addEntry(entry: KayanTargetSourceSetSpec) {
        val validEntry = requireValidEntry(entry)
        val mapping = validEntry.toMapping()
        val duplicate = entries
            .map(KayanTargetSourceSetSpec::toMapping)
            .firstOrNull { existingMapping -> existingMapping.sourceSetName == mapping.sourceSetName }

        if (duplicate == mapping) {
            return
        }
        if (duplicate != null) {
            throw PluginConfigurationError.DuplicateTargetSourceSet(
                sourceSetName = mapping.sourceSetName,
                firstTargetName = duplicate.targetName,
                duplicateTargetName = mapping.targetName,
            ).toGradleException()
        }

        entries += validEntry
        entryListeners.forEach { listener -> listener(mapping) }
    }

    private companion object {
        private val conventionalSourceSets: Map<String, String> = linkedMapOf(
            "android" to "androidMain",
            "ios" to "iosMain",
            "jvm" to "jvmMain",
            "js" to "jsMain",
            "wasmJs" to "wasmJsMain",
        )
    }
}

@OptIn(ExperimentalKayanGenerationApi::class)
internal fun KayanTargetSourceSetSpec.toMapping(): KayanTargetSourceSetMapping = KayanTargetSourceSetMapping(
    sourceSetName = sourceSetName.orNull.orEmpty().trim(),
    targetName = targetName.orNull.orEmpty().trim(),
    runtimeFlavor = runtimeFlavor,
)
