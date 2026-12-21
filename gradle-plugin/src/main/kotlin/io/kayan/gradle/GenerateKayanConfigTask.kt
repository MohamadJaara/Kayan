package io.kayan.gradle

import arrow.core.Either
import arrow.core.getOrElse
import arrow.core.left
import arrow.core.raise.either
import arrow.core.right
import com.squareup.kotlinpoet.TypeName
import io.kayan.ConfigDefinition
import io.kayan.ConfigFormat
import io.kayan.ConfigValue
import io.kayan.ConfigValueKind
import io.kayan.KayanValidationMode
import io.kayan.ResolvedConfigsByFlavor
import io.kayan.ResolvedFlavorConfig
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Comparator

@CacheableTask
internal abstract class GenerateKayanConfigTask : DefaultTask() {
    @get:Input
    public abstract val packageName: Property<String>

    @get:Input
    public abstract val flavor: Property<String>

    @get:Optional
    @get:Input
    public abstract val target: Property<String>

    @get:Input
    public abstract val generatedTargetNames: ListProperty<String>

    @get:Optional
    @get:Input
    public abstract val runtimeFlavorSelector: Property<String>

    @get:Optional
    @get:Input
    public abstract val runtimeFlavorKeys: ListProperty<String>

    @get:Optional
    @get:Input
    public abstract val runtimeFlavorBuildTimeKeys: ListProperty<String>

    @get:Optional
    @get:Input
    public abstract val runtimeFlavorFlavors: ListProperty<String>

    @get:Input
    public abstract val className: Property<String>

    @get:Input
    public abstract val kotlinPluginApplied: Property<Boolean>

    @get:Input
    public abstract val declarationMode: Property<KayanDeclarationMode>

    @get:Optional
    @get:Input
    public abstract val configuredKotlinSourceSetName: Property<String>

    @get:Optional
    @get:Input
    public abstract val availableKotlinSourceSetNames: ListProperty<String>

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

    @get:OutputDirectory
    public abstract val outputDir: DirectoryProperty

    @get:Input
    public abstract val schemaEntries: ListProperty<String>

    @get:Classpath
    public abstract val buildscriptClasspath: ConfigurableFileCollection

    @TaskAction
    public fun generate() {
        requireKotlinPlugin()
        requireConfiguredKotlinSourceSet()
        generateEither().getOrElse { throw it.toGradleException() }
    }

    private fun requireKotlinPlugin() {
        if (!kotlinPluginApplied.get()) {
            throw PluginConfigurationError.MissingKotlinPlugin.toGradleException()
        }
    }

    private fun requireConfiguredKotlinSourceSet() {
        val sourceSetName = configuredKotlinSourceSetName.orNull ?: return
        validateConfiguredSourceSetsEither(
            availableSourceSets = availableKotlinSourceSetNames.orNull.orEmpty().toSet(),
            configuredGenerations = listOf(
                TargetSourceGeneration(
                    sourceSetName = sourceSetName,
                    targetName = target.orNull.orEmpty(),
                    taskName = name,
                ),
            ),
        ).getOrElse { throw it.toGradleException() }
    }

    private fun generateEither(): Either<KayanGradleError, Unit> = either {
        val inputs = loadGenerationInputsEither().bind()
        val declarationNullability = resolveDeclarationNullabilityEither(inputs).bind()
        val resolvedFlavors = resolveFlavorsForEither(inputs).bind()
        val resolvedFlavor = resolvedFlavors?.let { requireResolvedFlavorEither(it, inputs.flavor).bind() }
        val runtimeFlavorConfigs = inputs.runtimeFlavor?.let { selection ->
            runtimeFlavorConfigsEither(
                selection = selection,
                resolved = requireNotNull(resolvedFlavors),
                schema = inputs.schema,
                targetName = requireNotNull(inputs.targetName),
            ).bind()
        }
        writeGeneratedSourceEither(inputs, runtimeFlavorConfigs, resolvedFlavor, declarationNullability).bind()
    }

    private fun renderCustomPropertiesEither(
        definitions: Collection<ConfigDefinition>,
        resolvedFlavor: ResolvedFlavorConfig?,
    ): Either<GenerationError, Map<ConfigDefinition, RenderedCustomProperty>> = either {
        val buildscriptClasspathLoader = createBuildscriptClasspathLoader(
            buildscriptClasspath = buildscriptClasspath,
            parentClassLoader = javaClass.classLoader,
        )
        buildscriptClasspathLoader?.use { classLoader ->
            renderCustomPropertiesWithLoaderEither(definitions, resolvedFlavor, classLoader).bind()
        } ?: renderCustomPropertiesWithLoaderEither(definitions, resolvedFlavor, null).bind()
    }

    private fun renderCustomPropertiesWithLoaderEither(
        definitions: Collection<ConfigDefinition>,
        resolvedFlavor: ResolvedFlavorConfig?,
        buildscriptClasspathLoader: URLClassLoader?,
    ): Either<GenerationError, Map<ConfigDefinition, RenderedCustomProperty>> = either {
        val adapterCache = mutableMapOf<String, LoadedCustomAdapter>()
        buildMap {
            for (definition in definitions) {
                val adapterClassName = definition.adapterClassName ?: continue
                val adapter = adapterCache[adapterClassName]
                    ?: loadAdapterEither(adapterClassName, buildscriptClasspathLoader).bind().also {
                        adapterCache[adapterClassName] = it
                    }

                validateAdapterEither(definition, adapter).bind()

                val expression = resolvedFlavor?.values?.get(definition)
                    ?.takeUnless { it is ConfigValue.NullValue }
                    ?.let { value ->
                        renderCustomExpressionEither(
                            definition = definition,
                            adapter = adapter,
                            rawValue = value,
                        ).bind()
                    }

                put(
                    definition,
                    RenderedCustomProperty(
                        typeName = adapter.kotlinType,
                        expression = expression,
                    ),
                )
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun renderCustomExpressionEither(
        definition: ConfigDefinition,
        adapter: LoadedCustomAdapter,
        rawValue: ConfigValue,
    ): Either<GenerationError, String> = either {
        val rawAdapterValue = rawValue.toRawValueEither().bind()
        val parsedValue = adapter.parse(definition, rawAdapterValue).bind()
        val rendered = adapter.renderKotlin(definition, parsedValue).bind()

        requireRenderedExpressionEither(definition, rendered).bind()
    }

    private fun loadAdapterEither(
        className: String,
        buildscriptClasspathLoader: URLClassLoader?,
    ): Either<GenerationError, LoadedCustomAdapter> = either {
        val loaderCandidates = listOfNotNull(
            buildscriptClasspathLoader,
            Thread.currentThread().contextClassLoader,
            javaClass.classLoader,
        ).distinct()

        val adapterClass = loaderCandidates.asSequence()
            .mapNotNull { classLoader ->
                Either.catch { Class.forName(className, true, classLoader) }.getOrNull()
            }
            .firstOrNull()
            ?: raise(GenerationError.AdapterClassNotFound(className))

        val objectInstance = Either.catch {
            adapterClass.getField("INSTANCE").get(null)
        }
        val instance = when (objectInstance) {
            is Either.Left -> {
                val constructed = Either.catch {
                    adapterClass.getDeclaredConstructor().newInstance()
                }
                when (constructed) {
                    is Either.Left -> raise(GenerationError.AdapterInstantiationFailure(className, constructed.value))
                    is Either.Right -> constructed.value
                }
            }

            is Either.Right -> objectInstance.value
        }

        loadedAdapterForEither(className, instance).bind()
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadedAdapterForEither(
        className: String,
        instance: Any,
    ): Either<GenerationError, LoadedCustomAdapter> = either {
        if (instance is BuildTimeConfigAdapter<*>) {
            return@either loadedTypedAdapter(instance as BuildTimeConfigAdapter<Any>)
        }

        val adapterClass = instance.javaClass
        val kotlinType = reflectiveTypeNamePropertyEither(adapterClass, instance, "kotlinType", className).bind()
        val rawKind = reflectiveRawKindPropertyEither(adapterClass, instance, className).bind()
        val parseMethod = reflectiveSingleArgumentMethodEither(adapterClass, "parse", className).bind()
        val renderMethod = reflectiveSingleArgumentMethodEither(
            adapterClass,
            "renderKotlin",
            className,
        ).bind()

        loadedReflectiveAdapter(
            className = className,
            instance = instance,
            rawKind = rawKind,
            kotlinType = kotlinType,
            parseMethod = parseMethod,
            renderMethod = renderMethod,
        )
    }

    private fun loadGenerationInputsEither(): Either<KayanGradleError, GenerationInputs> = either {
        val mode = declarationMode.orNull ?: KayanDeclarationMode.OBJECT
        val targetName = loadTargetNameEither(target.orNull, mode).bind()
        val schema = requireSchemaEither(schemaEntries.orNull.orEmpty()).bind()
        val buildFlavor = requireConfiguredEither(flavor.orNull, "flavor").bind()
        GenerationInputs(
            packageName = requirePackageNameEither(packageName.orNull).bind(),
            flavor = buildFlavor,
            targetName = targetName,
            generatedTargetNames = generatedTargetNames.orNull.orEmpty().map(String::trim).filter(String::isNotEmpty)
                .distinct(),
            className = requireClassNameEither(className.orNull).bind(),
            schema = schema,
            baseFile = requireExistingFileEither(baseConfigFile.asFile.get(), "base").bind(),
            customFile = customConfigFile.asFile.orNull?.let { file ->
                requireExistingFileEither(file, "custom").bind()
            },
            configFormat = configFormat.orNull ?: ConfigFormat.AUTO,
            validationMode = validationMode.orNull ?: KayanValidationMode.SUBSET,
            declarationMode = mode,
            runtimeFlavor = configuredRuntimeFlavor()?.let { runtimeFlavor ->
                runtimeFlavorSelectionEither(runtimeFlavor, schema, targetName, buildFlavor).bind()
            },
        )
    }

    private fun configuredRuntimeFlavor(): KayanRuntimeFlavor? {
        val keys = runtimeFlavorKeys.orNull.orEmpty()
        val selector = runtimeFlavorSelector.orNull
        return if (selector == null && keys.isEmpty()) {
            null
        } else {
            KayanRuntimeFlavor(
                selector = selector.orEmpty(),
                keys = keys,
                buildTimeKeys = runtimeFlavorBuildTimeKeys.getOrElse(emptyList()),
                flavors = runtimeFlavorFlavors.getOrElse(emptyList()),
            )
        }
    }

    private fun writeGeneratedSourceEither(
        inputs: GenerationInputs,
        runtimeFlavorConfigs: List<ResolvedFlavorConfig>?,
        resolvedFlavor: ResolvedFlavorConfig?,
        declarationNullability: Map<ConfigDefinition, Boolean>,
    ): Either<GenerationError, Unit> = either {
        val renderedCustomProperties = renderCustomPropertiesEither(
            definitions = inputs.schema.entries,
            resolvedFlavor = resolvedFlavor,
        ).bind()
        val runtimeFlavorBranches = inputs.runtimeFlavor?.let { selection ->
            RuntimeFlavorBranches(
                selector = selection.selector,
                definitions = selection.definitions,
                flavors = requireNotNull(runtimeFlavorConfigs)
                    .filter { flavorConfig -> flavorConfig.flavorName != inputs.flavor }
                    .map { flavorConfig ->
                        RuntimeFlavorBranch(
                            resolvedFlavorConfig = flavorConfig,
                            renderedCustomProperties = renderCustomPropertiesEither(
                                definitions = selection.definitions,
                                resolvedFlavor = flavorConfig,
                            ).bind(),
                        )
                    },
            )
        }
        val source = KayanConfigGenerator.generateEither(
            packageName = inputs.packageName,
            className = inputs.className,
            schema = inputs.schema,
            declarationMode = inputs.declarationMode,
            resolvedFlavorConfig = resolvedFlavor,
            renderedCustomProperties = renderedCustomProperties,
            declarationNullability = declarationNullability,
            runtimeFlavor = runtimeFlavorBranches,
        ).bind()

        val outputRoot = outputDir.get().asFile
        cleanOutputDirectoryEither(outputRoot).bind()
        val packagePath = inputs.packageName.replace('.', File.separatorChar)
        val outputFile = File(outputRoot, "$packagePath/${inputs.className}.kt")
        val parent = outputFile.parentFile
        if (!parent.exists() && !parent.mkdirs()) {
            raise(GenerationError.DirectoryCreationFailure(parent.path))
        }

        val writeResult = Either.catch {
            outputFile.writeText(source)
        }
        when (writeResult) {
            is Either.Left -> raise(GenerationError.FileWriteFailure(outputFile.path, writeResult.value))
            is Either.Right -> writeResult.value
        }
    }

    private fun cleanOutputDirectoryEither(outputRoot: File): Either<GenerationError, Unit> = either {
        val outputPath = outputRoot.toPath()
        if (!Files.exists(outputPath, LinkOption.NOFOLLOW_LINKS)) {
            return@either
        }

        val cleanupResult = Either.catch {
            Files.walk(outputPath).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach(Files::delete)
            }
        }
        when (cleanupResult) {
            is Either.Left -> raise(GenerationError.DirectoryCleanupFailure(outputRoot.path, cleanupResult.value))
            is Either.Right -> cleanupResult.value
        }
    }
}

private fun GenerateKayanConfigTask.resolveDeclarationNullabilityEither(
    inputs: GenerationInputs,
): Either<KayanGradleError, Map<ConfigDefinition, Boolean>> = when {
    inputs.declarationMode == KayanDeclarationMode.OBJECT -> emptyMap<ConfigDefinition, Boolean>().right()

    else -> {
        val targetNames = inputs.generatedTargetNames.ifEmpty {
            listOfNotNull(inputs.targetName)
        }
        if (targetNames.isEmpty()) {
            emptyMap<ConfigDefinition, Boolean>().right()
        } else {
            resolveTargetDeclarationNullabilityEither(
                schema = inputs.schema,
                flavorName = inputs.flavor,
                targetNames = targetNames,
                baseFile = inputs.baseFile,
                customFile = inputs.customFile,
                configFormat = inputs.configFormat,
                validationMode = inputs.validationMode,
            )
        }
    }
}

private fun resolveFlavorsForEither(inputs: GenerationInputs): Either<KayanGradleError, ResolvedConfigsByFlavor?> =
    if (!inputs.declarationMode.requiresResolvedFlavor()) {
        null.right()
    } else {
        resolveConfigEither(
            schema = inputs.schema,
            baseFile = inputs.baseFile,
            customFile = inputs.customFile,
            configFormat = inputs.configFormat,
            validationMode = inputs.validationMode,
            targetName = inputs.targetName,
        )
    }

private fun createBuildscriptClasspathLoader(
    buildscriptClasspath: ConfigurableFileCollection,
    parentClassLoader: ClassLoader,
): URLClassLoader? = buildscriptClasspath.files
    .takeIf { it.isNotEmpty() }
    ?.let { files ->
        URLClassLoader(
            files.map { it.toURI().toURL() }.toTypedArray(),
            parentClassLoader,
        )
    }

private fun validateAdapterEither(
    definition: ConfigDefinition,
    adapter: LoadedCustomAdapter,
): Either<GenerationError, Unit> = when {
    adapter.rawKind != definition.kind -> {
        GenerationError.AdapterRawKindMismatch(definition, adapter.rawKind).left()
    }

    else -> Unit.right()
}

private fun reflectiveTypeNamePropertyEither(
    adapterClass: Class<*>,
    instance: Any,
    propertyName: String,
    className: String,
): Either<GenerationError, TypeName> {
    val getterValue = Either.catch {
        adapterClass.getMethod(getterName(propertyName)).invoke(instance)
    }
    val value = when (getterValue) {
        is Either.Left -> {
            val fieldValue = Either.catch {
                adapterClass.getDeclaredField(propertyName).apply { isAccessible = true }.get(instance)
            }
            when (fieldValue) {
                is Either.Left -> {
                    return GenerationError.MissingAdapterProperty(
                        className = className,
                        propertyName = propertyName,
                        cause = fieldValue.value,
                    ).left()
                }

                is Either.Right -> fieldValue.value
            }
        }

        is Either.Right -> getterValue.value
    }

    return (value as? TypeName)?.right()
        ?: GenerationError.AdapterPropertyWrongType(className, propertyName, "TypeName").left()
}

private fun reflectiveRawKindPropertyEither(
    adapterClass: Class<*>,
    instance: Any,
    className: String,
): Either<GenerationError, ConfigValueKind> {
    val rawValue = when (val result = reflectiveRawKindValueEither(adapterClass, instance, className)) {
        is Either.Left -> return result
        is Either.Right -> result.value
    }

    return when (rawValue) {
        is ConfigValueKind -> rawValue.right()

        is String -> when (val parsedKind = Either.catch { ConfigValueKind.valueOf(rawValue) }) {
            is Either.Left -> GenerationError.InvalidAdapterRawKind(
                className = className,
                rawKind = rawValue,
                cause = parsedKind.value,
            ).left()

            is Either.Right -> parsedKind.value.right()
        }

        else -> GenerationError.AdapterPropertyWrongType(
            className = className,
            propertyName = "rawKind",
            expectedType = "ConfigValueKind or a valid ConfigValueKind name",
        ).left()
    }
}

private fun reflectiveRawKindValueEither(
    adapterClass: Class<*>,
    instance: Any,
    className: String,
): Either<GenerationError, Any?> = when (val getter = Either.catch { adapterClass.getMethod(getterName("rawKind")) }) {
    is Either.Left -> when (val cause = getter.value) {
        is NoSuchMethodException -> reflectiveRawKindFieldValueEither(adapterClass, instance, className)
        else -> GenerationError.AdapterPropertyReadFailure(className, "rawKind", cause).left()
    }

    is Either.Right -> when (val value = Either.catch { getter.value.invoke(instance) }) {
        is Either.Left -> GenerationError.AdapterPropertyReadFailure(
            className = className,
            propertyName = "rawKind",
            cause = (value.value as? InvocationTargetException)?.targetException ?: value.value,
        ).left()

        is Either.Right -> value.value.right()
    }
}

private fun reflectiveRawKindFieldValueEither(
    adapterClass: Class<*>,
    instance: Any,
    className: String,
): Either<GenerationError, Any?> = when (val field = Either.catch { adapterClass.getDeclaredField("rawKind") }) {
    is Either.Left -> when (val cause = field.value) {
        is NoSuchFieldException -> GenerationError.MissingAdapterProperty(className, "rawKind", cause).left()
        else -> GenerationError.AdapterPropertyReadFailure(className, "rawKind", cause).left()
    }

    is Either.Right -> when (
        val value = Either.catch {
            field.value.apply { isAccessible = true }.get(instance)
        }
    ) {
        is Either.Left -> GenerationError.AdapterPropertyReadFailure(className, "rawKind", value.value).left()
        is Either.Right -> value.value.right()
    }
}

/**
 * Loads the configured target name for source generation.
 *
 * A target is only required for [KayanDeclarationMode.ACTUAL], because target
 * overlays are resolved only when generating target-specific `actual` objects.
 * For [KayanDeclarationMode.OBJECT] and [KayanDeclarationMode.EXPECT], the
 * target is ignored and this returns `null`.
 */
private fun loadTargetNameEither(
    targetName: String?,
    declarationMode: KayanDeclarationMode,
): Either<PluginConfigurationError, String?> {
    if (!declarationMode.requiresTargetName()) {
        return null.right()
    }

    return requireConfiguredEither(targetName, "target").map(String::trim)
}

private fun KayanDeclarationMode.requiresResolvedFlavor(): Boolean = this != KayanDeclarationMode.EXPECT

private fun KayanDeclarationMode.requiresTargetName(): Boolean = this == KayanDeclarationMode.ACTUAL
