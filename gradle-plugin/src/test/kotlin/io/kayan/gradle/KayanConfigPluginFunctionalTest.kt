package io.kayan.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KayanConfigPluginFunctionalTest {
    @Test
    fun subprojectInheritsRootConfigAndCanOverrideInheritedFlavor() {
        val projectDir = createMultiProject(
            rootBuildScript = """
                plugins {
                    kotlin("jvm") version "2.3.21" apply false
                    id("io.github.mohamadjaara.kayan")
                }

                repositories {
                    google()
                    mavenCentral()
                }

                kayanRoot {
                    flavor.set("prod")
                    baseConfigFile.set(layout.projectDirectory.file("shared.json"))
                    schema {
                        boolean("feature_search_enabled", "FEATURE_SEARCH_ENABLED", required = true)
                    }
                }
            """.trimIndent(),
            childBuildScript = """
                plugins {
                    kotlin("jvm")
                    id("io.github.mohamadjaara.kayan")
                }

                repositories {
                    google()
                    mavenCentral()
                }

                kayan {
                    inheritFromRoot()
                    packageName.set("sample.feature")
                    className.set("FeatureConfig")
                    flavor.set("staging")
                    schema {
                        include("feature_search_enabled")
                    }
                }
            """.trimIndent(),
            sharedConfigJson = """
                {
                  "flavors": {
                    "prod": {
                      "feature_search_enabled": false
                    },
                    "staging": {
                      "feature_search_enabled": true
                    }
                  }
                }
            """.trimIndent(),
            childSource = """
                package sample

                import sample.feature.FeatureConfig

                val featureSearchEnabled: Boolean = FeatureConfig.FEATURE_SEARCH_ENABLED
            """.trimIndent(),
        )

        val result = gradleRunner(projectDir, ":feature:compileKotlin").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":feature:generateKayanConfig")?.outcome)
        val generatedFile = File(projectDir, "feature/build/generated/kayan/kotlin/sample/feature/FeatureConfig.kt")
        assertTrue(generatedFile.exists())
        assertTrue(generatedFile.readText().contains("public const val FEATURE_SEARCH_ENABLED: Boolean = true"))
    }

    @Test
    fun subprojectInheritsRootSchemaAndGeneratesEnumActualsForConfiguredKmpTargetSourceSets() {
        val projectDir = createMultiProject(
            rootBuildScript = """
                plugins {
                    kotlin("multiplatform") version "2.3.21" apply false
                    id("io.github.mohamadjaara.kayan")
                }

                repositories {
                    google()
                    mavenCentral()
                }

                kayanRoot {
                    flavor.set("default")
                    baseConfigFile.set(layout.projectDirectory.file("kalium.yaml"))
                    configFormat.set(io.kayan.ConfigFormat.YAML)
                    schema {
                        boolean("use_unified_core_crypto", "USE_UNIFIED_CORE_CRYPTO", required = true)
                        enum(
                            "provider_cache_scope",
                            "PROVIDER_CACHE_SCOPE",
                            "sample.buildflags.ProviderCacheScope",
                            required = true,
                        )
                        boolean("sqliter_full_traces", "SQLITER_FULL_TRACES", required = true)
                        string("sqliter_trace_file", "SQLITER_TRACE_FILE", required = true)
                    }
                }
            """.trimIndent(),
            childBuildScript = """
                @file:OptIn(io.kayan.gradle.ExperimentalKayanGenerationApi::class)

                import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

                plugins {
                    kotlin("multiplatform")
                    id("io.github.mohamadjaara.kayan")
                }

                repositories {
                    google()
                    mavenCentral()
                }

                kotlin {
                    jvm()

                    sourceSets {
                        val commonMain by getting
                        val appleMain by creating {
                            dependsOn(commonMain)
                        }
                    }
                }

                kayan {
                    inheritFromRoot()
                    packageName.set("sample.usernetwork.di")
                    className.set("UserNetworkBuildConfig")
                    targets {
                        jvm()
                        sourceSet(sourceSetName = "appleMain", targetName = "apple")
                    }
                    schema {
                        include("provider_cache_scope")
                    }
                }

                tasks.register("assertKayanTargetSourceWiring") {
                    doLast {
                        val kotlinExtension = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
                        val generatedCommonDir = layout.buildDirectory.dir("generated/kayan/kotlin").get().asFile
                        val generatedJvmDir = layout.buildDirectory
                            .dir("generated/kayan-targets/kotlin/jvmMain")
                            .get()
                            .asFile
                        val generatedAppleDir = layout.buildDirectory
                            .dir("generated/kayan-targets/kotlin/appleMain")
                            .get()
                            .asFile

                        val commonSourceSet = kotlinExtension.sourceSets.getByName("commonMain")
                        val jvmSourceSet = kotlinExtension.sourceSets.getByName("jvmMain")
                        val appleSourceSet = kotlinExtension.sourceSets.getByName("appleMain")
                        val commonBuildDependencies =
                            commonSourceSet.kotlin.sourceDirectories.buildDependencies.getDependencies(null).map { it.name }.toSet()
                        val jvmBuildDependencies =
                            jvmSourceSet.kotlin.sourceDirectories.buildDependencies.getDependencies(null).map { it.name }.toSet()
                        val appleBuildDependencies =
                            appleSourceSet.kotlin.sourceDirectories.buildDependencies.getDependencies(null).map { it.name }.toSet()

                        check(generatedCommonDir in commonSourceSet.kotlin.srcDirs) {
                            "Expected commonMain to include generated common Kayan sources."
                        }
                        check(generatedJvmDir in jvmSourceSet.kotlin.srcDirs) {
                            "Expected jvmMain to include generated Kayan target sources."
                        }
                        check(generatedAppleDir in appleSourceSet.kotlin.srcDirs) {
                            "Expected appleMain to include generated Kayan target sources."
                        }
                        check("generateKayanConfig" in commonBuildDependencies) {
                            "Expected commonMain generated Kayan sources to be built by generateKayanConfig, " +
                                "but found ${'$'}commonBuildDependencies."
                        }
                        check("generateKayanJvmMainConfig" in jvmBuildDependencies) {
                            "Expected jvmMain generated Kayan sources to be built by generateKayanJvmMainConfig, " +
                                "but found ${'$'}jvmBuildDependencies."
                        }
                        check("generateKayanAppleMainConfig" in appleBuildDependencies) {
                            "Expected appleMain generated Kayan sources to be built by generateKayanAppleMainConfig, " +
                                "but found ${'$'}appleBuildDependencies."
                        }
                    }
                }
            """.trimIndent(),
            sharedConfigJson = """
                flavors:
                  default:
                    use_unified_core_crypto: false
                    provider_cache_scope: LOCAL
                    targets:
                      jvm:
                        provider_cache_scope: GLOBAL
                      apple:
                        use_unified_core_crypto: true
                        provider_cache_scope: GLOBAL
                    sqliter_full_traces: false
                    sqliter_trace_file: ""
            """.trimIndent(),
            childSource = """
                package sample.usernetwork

                import sample.buildflags.ProviderCacheScope
                import sample.usernetwork.di.UserNetworkBuildConfig

                val providerCacheScope: ProviderCacheScope =
                    UserNetworkBuildConfig.PROVIDER_CACHE_SCOPE
            """.trimIndent(),
            childSourceDir = "src/commonMain/kotlin",
            childExtraSources = mapOf(
                "src/commonMain/kotlin/sample/buildflags/ProviderCacheScope.kt" to """
                    package sample.buildflags

                    enum class ProviderCacheScope {
                        LOCAL,
                        GLOBAL,
                    }
                """.trimIndent(),
                "src/commonMain/kotlin/sample/usernetwork/di/ProviderCacheScope.kt" to """
                    package sample.usernetwork.di

                    typealias ProviderCacheScope = sample.buildflags.ProviderCacheScope

                    internal val providerCacheScopeAlias: ProviderCacheScope
                        get() = UserNetworkBuildConfig.PROVIDER_CACHE_SCOPE
                """.trimIndent(),
            ),
            sharedConfigFileName = "kalium.yaml",
        )

        val result = gradleRunner(
            projectDir,
            ":feature:assertKayanTargetSourceWiring",
            ":feature:compileKotlinJvm",
            ":feature:generateKayanAppleMainConfig",
        ).build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":feature:assertKayanTargetSourceWiring")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":feature:generateKayanConfig")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":feature:generateKayanJvmMainConfig")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":feature:generateKayanAppleMainConfig")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":feature:compileKotlinJvm")?.outcome)

        val expectFile = File(
            projectDir,
            "feature/build/generated/kayan/kotlin/sample/usernetwork/di/UserNetworkBuildConfig.kt",
        )
        val jvmActualFile = File(
            projectDir,
            "feature/build/generated/kayan-targets/kotlin/jvmMain/sample/usernetwork/di/UserNetworkBuildConfig.kt",
        )
        val appleActualFile = File(
            projectDir,
            "feature/build/generated/kayan-targets/kotlin/appleMain/sample/usernetwork/di/UserNetworkBuildConfig.kt",
        )

        assertTrue(expectFile.exists())
        assertTrue(jvmActualFile.exists())
        assertTrue(appleActualFile.exists())

        val expectSource = expectFile.readText()
        val jvmActualSource = jvmActualFile.readText()
        val appleActualSource = appleActualFile.readText()

        assertTrue(expectSource.contains("import sample.buildflags.ProviderCacheScope"))
        assertTrue(expectSource.contains("public expect object UserNetworkBuildConfig"))
        assertTrue(expectSource.contains("public val PROVIDER_CACHE_SCOPE: ProviderCacheScope"))

        assertTrue(jvmActualSource.contains("import sample.buildflags.ProviderCacheScope"))
        assertTrue(jvmActualSource.contains("public actual object UserNetworkBuildConfig"))
        assertContainsNormalized(
            jvmActualSource,
            "public actual val PROVIDER_CACHE_SCOPE: ProviderCacheScope = sample.buildflags.ProviderCacheScope.GLOBAL",
        )

        assertTrue(appleActualSource.contains("import sample.buildflags.ProviderCacheScope"))
        assertTrue(appleActualSource.contains("public actual object UserNetworkBuildConfig"))
        assertContainsNormalized(
            appleActualSource,
            "public actual val PROVIDER_CACHE_SCOPE: ProviderCacheScope = sample.buildflags.ProviderCacheScope.GLOBAL",
        )
    }

    @Test
    fun generatesConfigFromBaseFileAndCompilesCommonCode() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod",
                      "feature_search_enabled": false
                    }
                  },
                  "brand_name": "Example"
                }
            """.trimIndent(),
            commonSource = """
                package sample

                import sample.config.KayanConfig

                val bundleId: String = KayanConfig.BUNDLE_ID
                val brandName: String? = KayanConfig.BRAND_NAME
            """.trimIndent(),
        )

        val result = gradleRunner(projectDir, "compileKotlinJvm")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanConfig")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":exportKayanSchema")?.outcome)
        val generatedFile = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt")
        val jsonSchemaFile = File(projectDir, "build/generated/kayan/schema/kayan.schema.json")
        val markdownSchemaFile = File(projectDir, "build/generated/kayan/schema/SCHEMA.md")
        assertTrue(generatedFile.exists())
        assertTrue(jsonSchemaFile.exists())
        assertTrue(markdownSchemaFile.exists())
        assertTrue(generatedFile.readText().contains("public object KayanConfig"))
        assertTrue(generatedFile.readText().contains("public const val BUNDLE_ID: String = \"com.example.prod\""))
        assertTrue(jsonSchemaFile.readText().contains("\"x-kayan-propertyName\": \"BUNDLE_ID\""))
        assertTrue(markdownSchemaFile.readText().contains("| `bundle_id` | `BUNDLE_ID` | `string` | Yes |"))
    }

    @Test
    fun generatesCollectionsAndAppliesCustomOverrides() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    customConfigFile.set(layout.projectDirectory.file("custom-overrides.json"))
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  },
                  "brand_name": "Base",
                  "regional_support_links": {
                    "example.com": ["sha-a"]
                  },
                  "support_links": ["https://example.com/help"]
                }
            """.trimIndent(),
            customJson = """
                {
                  "flavors": {
                    "prod": {
                      "brand_name": "Custom Flavor"
                    }
                  },
                  "support_links": ["https://custom.example.com/help"]
                }
            """.trimIndent(),
            commonSource = """
                package sample

                import sample.config.KayanConfig

                val links = KayanConfig.SUPPORT_LINKS
                val regionalLinks = KayanConfig.REGIONAL_SUPPORT_LINKS
            """.trimIndent(),
        )

        gradleRunner(projectDir, "compileKotlinJvm").build()

        val generatedFile = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt")
        val generatedText = generatedFile.readText()
        assertContainsNormalized(
            generatedText,
            "public val SUPPORT_LINKS: List<String> = listOf(\"https://custom.example.com/help\")",
        )
        assertContainsNormalized(
            generatedText,
            "public val REGIONAL_SUPPORT_LINKS: Map<String, List<String>> = " +
                "mapOf(\"example.com\" to listOf(\"sha-a\"))",
        )
        assertTrue(generatedText.contains("public val BRAND_NAME: String = \"Custom Flavor\""))
    }

    @Test
    fun generatesConfigFromYamlFiles() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    baseConfigFile.set(layout.projectDirectory.file("default.yaml"))
                    customConfigFile.set(layout.projectDirectory.file("custom-overrides.yaml"))
                    configFormat.set(io.kayan.ConfigFormat.YAML)
                """.trimIndent(),
            ),
            baseJson = """
                flavors:
                  prod:
                    bundle_id: com.example.prod
                brand_name: Base
                support_links:
                  - https://example.com/help
            """.trimIndent(),
            customJson = """
                flavors:
                  prod:
                    brand_name: Custom Flavor
                support_links:
                  - https://custom.example.com/help
            """.trimIndent(),
            commonSource = """
                package sample

                import sample.config.KayanConfig

                val bundleId: String = KayanConfig.BUNDLE_ID
                val brandName: String? = KayanConfig.BRAND_NAME
                val links = KayanConfig.SUPPORT_LINKS
            """.trimIndent(),
            baseFileName = "default.yaml",
            customFileName = "custom-overrides.yaml",
        )

        val result = gradleRunner(projectDir, "compileKotlinJvm").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanConfig")?.outcome)
        val generatedFile = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt")
        val generatedText = generatedFile.readText()
        assertTrue(generatedText.contains("public const val BUNDLE_ID: String = \"com.example.prod\""))
        assertTrue(generatedText.contains("public val BRAND_NAME: String = \"Custom Flavor\""))
        assertTrue(
            generatedText.contains(
                "public val SUPPORT_LINKS: List<String> = listOf(\"https://custom.example.com/help\")",
            ),
        )
    }

    @Test
    fun generatesExpectInCommonMainAndActualForConfiguredConvenienceTarget() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    targets("jvm")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "targets": {
                        "jvm": {
                          "bundle_id": "com.example.jvm"
                        }
                      }
                    }
                  },
                  "brand_name": "Example"
                }
            """.trimIndent(),
            commonSource = """
                package sample

                import sample.config.KayanConfig

                val bundleId: String = KayanConfig.BUNDLE_ID
                val brandName: String? = KayanConfig.BRAND_NAME
            """.trimIndent(),
        )

        val result = gradleRunner(projectDir, "compileKotlinJvm").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanConfig")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanJvmMainConfig")?.outcome)
        val expectFile = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt")
        val actualFile = File(projectDir, "build/generated/kayan-targets/kotlin/jvmMain/sample/config/KayanConfig.kt")
        assertTrue(expectFile.exists())
        assertTrue(actualFile.exists())
        assertTrue(expectFile.readText().contains("public expect object KayanConfig"))
        assertTrue(actualFile.readText().contains("public actual object KayanConfig"))
        assertTrue(actualFile.readText().contains("public actual val BUNDLE_ID: String = \"com.example.jvm\""))
    }

    @Test
    fun generatesRuntimeFlavorSelectionForListedTargetKeys() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    customConfigFile.set(layout.projectDirectory.file("custom-overrides.json"))
                    targets {
                        jvm {
                            runtimeFlavor(
                                selector = "sample.config.hostFlavor",
                                keys = listOf("feature_search_enabled", "brand_name", "max_workspace_count"),
                                buildTimeKeys = listOf("bundle_id"),
                            )
                        }
                    }
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "brand_name": "Example",
                  "feature_search_enabled": false,
                  "max_workspace_count": 3,
                  "flavors": {
                    "prod": { "bundle_id": "com.example.prod" },
                    "dev": {
                      "bundle_id": "com.example.dev",
                      "targets": { "jvm": { "feature_search_enabled": true } }
                    },
                    "beta": { "bundle_id": "com.example.beta", "brand_name": "Example Beta" }
                  }
                }
            """.trimIndent(),
            customJson = """
                {
                  "flavors": {
                    "beta": { "brand_name": "Example Custom Beta" }
                  }
                }
            """.trimIndent(),
            commonSource = """
                package sample

                import sample.config.KayanConfig

                val searchEnabled: Boolean = KayanConfig.FEATURE_SEARCH_ENABLED
                val brandName: String = KayanConfig.BRAND_NAME
            """.trimIndent(),
        )
        File(projectDir, "src/jvmMain/kotlin/sample/config/HostFlavor.kt").apply {
            parentFile.mkdirs()
            writeText("package sample.config\n\nval hostFlavor: String? = System.getProperty(\"flavor\")\n")
        }

        gradleRunner(projectDir, "compileKotlinJvm").build()

        val expectText = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt").readText()
        val actualText = File(
            projectDir,
            "build/generated/kayan-targets/kotlin/jvmMain/sample/config/KayanConfig.kt",
        ).readText()
        assertTrue(expectText.contains("public val FEATURE_SEARCH_ENABLED: Boolean\n"))
        assertTrue(actualText.contains("import sample.config.hostFlavor as kayanRuntimeFlavor"))
        assertContainsNormalized(
            actualText,
            "public actual val BRAND_NAME: String = when (kayanRuntimeFlavor) { " +
                "\"beta\" -> \"Example Custom Beta\" else -> \"Example\" }",
        )
        assertContainsNormalized(
            actualText,
            "public actual val FEATURE_SEARCH_ENABLED: Boolean = when (kayanRuntimeFlavor) { " +
                "\"dev\" -> true else -> false }",
        )
        assertTrue(actualText.contains("public actual val MAX_WORKSPACE_COUNT: Int = 3"))
        assertTrue(actualText.contains("public actual val BUNDLE_ID: String = \"com.example.prod\""))
    }

    @Test
    fun failsOnUnclassifiedRuntimeFlavorKeyUntilListedAsBuildTimeKey() {
        val runtimeFlavorBuildScript = { extraArgument: String ->
            buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    targets {
                        jvm {
                            runtimeFlavor(
                                selector = "sample.config.hostFlavor",
                                keys = listOf("feature_search_enabled"),
                                $extraArgument
                            )
                        }
                    }
                """.trimIndent(),
            )
        }
        val projectDir = createProject(
            buildScript = runtimeFlavorBuildScript(""),
            baseJson = """
                {
                  "feature_search_enabled": false,
                  "flavors": {
                    "prod": { "bundle_id": "com.example.prod" },
                    "dev": { "bundle_id": "com.example.dev", "feature_search_enabled": true }
                  }
                }
            """.trimIndent(),
            commonSource = "package sample",
        )
        File(projectDir, "src/jvmMain/kotlin/sample/config/HostFlavor.kt").apply {
            parentFile.mkdirs()
            writeText("package sample.config\n\nval hostFlavor: String? = null\n")
        }

        val failure = gradleRunner(projectDir, "validateKayanConfig", "generateKayanJvmMainConfig", "--continue")
            .buildAndFail()

        assertEquals(TaskOutcome.FAILED, failure.task(":validateKayanConfig")?.outcome)
        assertEquals(TaskOutcome.FAILED, failure.task(":generateKayanJvmMainConfig")?.outcome)
        assertTrue(
            failure.output.contains(
                "Kayan key 'bundle_id' differs across flavors for target 'jvm' " +
                    "(prod=\"com.example.prod\", dev=\"com.example.dev\") but is not listed",
            ),
        )

        File(projectDir, "build.gradle.kts")
            .writeText(runtimeFlavorBuildScript("buildTimeKeys = listOf(\"bundle_id\"),"))
        val result = gradleRunner(projectDir, "validateKayanConfig", "compileKotlinJvm").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":validateKayanConfig")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanJvmMainConfig")?.outcome)
    }

    @Test
    fun cleansOutputDirectoryBeforeWritingGeneratedSource() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  }
                }
            """.trimIndent(),
            commonSource = """
                package sample

                import sample.config.KayanConfig

                val bundleId: String = KayanConfig.BUNDLE_ID
            """.trimIndent(),
        )
        val staleFile = File(projectDir, "build/generated/kayan/kotlin/sample/old/OldKayanConfig.kt")
        staleFile.parentFile.mkdirs()
        staleFile.writeText("stale content")
        val generatedFile = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt")

        gradleRunner(projectDir, "generateKayanConfig").build()

        assertFalse(staleFile.exists())
        assertTrue(generatedFile.exists())
        assertTrue(generatedFile.readText().contains("public object KayanConfig"))
    }

    @Test
    fun cleansSymlinkedOutputWithoutDeletingTargetContents() {
        val projectDir = createProjectForOutputCleanup()
        val victimDir = createTempDirectory("kayan-output-victim").toFile()
        val victimFile = File(victimDir, "important.txt").apply { writeText("keep me") }
        val outputDir = File(projectDir, "build/generated/kayan/kotlin")
        outputDir.parentFile.mkdirs()
        Files.createSymbolicLink(outputDir.toPath(), victimDir.toPath())

        val result = gradleRunner(projectDir, "generateKayanConfig").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanConfig")?.outcome)
        assertTrue(victimFile.exists())
        assertFalse(Files.isSymbolicLink(outputDir.toPath()))
        assertTrue(File(outputDir, "sample/config/KayanConfig.kt").exists())
    }

    @Test
    fun cleansNestedSymlinkWithoutDeletingTargetContents() {
        val projectDir = createProjectForOutputCleanup()
        val victimDir = createTempDirectory("kayan-nested-victim").toFile()
        val victimFile = File(victimDir, "important.txt").apply { writeText("keep me") }
        val outputDir = File(projectDir, "build/generated/kayan/kotlin").apply { mkdirs() }
        Files.createSymbolicLink(File(outputDir, "linked").toPath(), victimDir.toPath())

        val result = gradleRunner(projectDir, "generateKayanConfig").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanConfig")?.outcome)
        assertTrue(victimFile.exists())
        assertFalse(File(outputDir, "linked").exists())
        assertTrue(File(outputDir, "sample/config/KayanConfig.kt").exists())
    }

    @Test
    fun generatesRicherBuiltInTypesAndSchemaDrivenNullability() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    customConfigFile.set(layout.projectDirectory.file("custom-overrides.json"))
                """.trimIndent(),
                schemaBlock = """
                    long("max_cache_bytes", "MAX_CACHE_BYTES")
                    double("rollout_ratio", "ROLLOUT_RATIO")
                    stringMap("support_labels", "SUPPORT_LABELS")
                    enumValue("release_stage", "RELEASE_STAGE", "sample.ReleaseStage")
                    string("support_email", "SUPPORT_EMAIL", nullable = true)
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod",
                      "release_stage": "beta"
                    }
                  },
                  "max_cache_bytes": 9876543210,
                  "support_labels": {
                    "channel": "stable"
                  },
                  "rollout_ratio": 0.75,
                  "support_email": "base@example.com"
                }
            """.trimIndent(),
            customJson = """
                {
                  "flavors": {
                    "prod": {
                      "support_email": null
                    }
                  }
                }
            """.trimIndent(),
            commonSource = """
                package sample

                import sample.config.KayanConfig

                enum class ReleaseStage {
                    BETA,
                    PROD,
                }

                val cacheBytes: Long = KayanConfig.MAX_CACHE_BYTES
                val rolloutRatio: Double = KayanConfig.ROLLOUT_RATIO
                val supportLabels: Map<String, String> = KayanConfig.SUPPORT_LABELS
                val releaseStage: ReleaseStage = KayanConfig.RELEASE_STAGE
                val supportEmail: String? = KayanConfig.SUPPORT_EMAIL
            """.trimIndent(),
        )

        gradleRunner(projectDir, "compileKotlinJvm").build()

        val generatedFile = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt")
        val jsonSchemaFile = File(projectDir, "build/generated/kayan/schema/kayan.schema.json")
        val markdownSchemaFile = File(projectDir, "build/generated/kayan/schema/SCHEMA.md")
        val generatedText = generatedFile.readText()
        assertContainsNormalized(generatedText, "public val MAX_CACHE_BYTES: Long = 9_876_543_210L")
        assertTrue(generatedText.contains("public val ROLLOUT_RATIO: Double = 0.75"))
        assertContainsNormalized(
            generatedText,
            "public val SUPPORT_LABELS: Map<String, String> = mapOf(\"channel\" to \"stable\")",
        )
        assertContainsNormalized(
            generatedText,
            "public val RELEASE_STAGE: ReleaseStage = sample.ReleaseStage.BETA",
        )
        assertTrue(generatedText.contains("public val SUPPORT_EMAIL: String? = null"))
        assertTrue(jsonSchemaFile.readText().contains("\"x-kayan-nullable\": true"))
        assertTrue(jsonSchemaFile.readText().contains("\"x-kayan-enumType\": \"sample.ReleaseStage\""))
        assertTrue(
            markdownSchemaFile.readText().contains(
                "Allows explicit null values.",
            ),
        )
    }

    @Test
    fun failsWhenCustomConfigOverridesProtectedKey() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    customConfigFile.set(layout.projectDirectory.file("custom-overrides.json"))
                """.trimIndent(),
                schemaBlock = """
                    string("api_secret", "API_SECRET", preventOverride = true)
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod",
                      "api_secret": "base-secret"
                    }
                  }
                }
            """.trimIndent(),
            customJson = """
                {
                  "flavors": {},
                  "api_secret": "custom-secret"
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val result = gradleRunner(projectDir, "generateKayanConfig").buildAndFail()

        assertTrue(result.output.contains("Key 'api_secret'"))
        assertTrue(result.output.contains("preventOverride"))
    }

    @Test
    fun failsWhenPackageNameIsMissing() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    flavor.set("prod")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  }
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val result = gradleRunner(projectDir, "generateKayanConfig").buildAndFail()
        assertTrue(result.output.contains("packageName"))
    }

    @Test
    fun failsWhenFlavorIsMissing() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  }
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val result = gradleRunner(projectDir, "generateKayanConfig").buildAndFail()
        assertTrue(result.output.contains("flavor"))
    }

    @Test
    fun failsOnUnknownKeys() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    validationMode.set(io.kayan.KayanValidationMode.STRICT)
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod",
                      "unknown_key": true
                    }
                  }
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val result = gradleRunner(projectDir, "generateKayanConfig").buildAndFail()
        assertTrue(result.output.contains("Unknown key 'unknown_key'"))
    }

    @Test
    fun defaultsToSubsetValidationForSharedConfigKeysIncludingTargets() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    targets("jvm")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "unknown_root_key": true,
                  "targets": {
                    "jvm": {
                      "brand_name": "Base JVM",
                      "unknown_default_target_key": "ignored"
                    }
                  },
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod",
                      "targets": {
                        "jvm": {
                          "brand_name": "Prod JVM",
                          "unknown_flavor_target_key": 1
                        }
                      }
                    }
                  }
                }
            """.trimIndent(),
            commonSource = """
                package sample

                import sample.config.KayanConfig

                val bundleId: String = KayanConfig.BUNDLE_ID
                val brandName: String? = KayanConfig.BRAND_NAME
            """.trimIndent(),
        )

        val result = gradleRunner(projectDir, "compileKotlinJvm").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanConfig")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanJvmMainConfig")?.outcome)
        val actualFile = File(projectDir, "build/generated/kayan-targets/kotlin/jvmMain/sample/config/KayanConfig.kt")
        assertTrue(actualFile.exists())
        assertTrue(actualFile.readText().contains("public actual val BRAND_NAME: String = \"Prod JVM\""))
    }

    @Test
    fun failsTargetGenerationWhenConfiguredSourceSetDoesNotExist() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    targets {
                        sourceSet(sourceSetName = "appleMain", targetName = "apple")
                    }
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod",
                      "targets": {
                        "apple": {
                          "bundle_id": "com.example.apple"
                        }
                      }
                    }
                  }
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val result = gradleRunner(projectDir, "generateKayanAppleMainConfig").buildAndFail()

        assertTrue(
            result.output.contains("Kayan target source generation could not find Kotlin source set 'appleMain'."),
        )
        assertTrue(result.output.contains("'commonMain'"))
        assertTrue(result.output.contains("'jvmMain'"))
    }

    @Test
    fun reusesConfigurationCacheForTargetSourceGeneration() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                    targets("jvm")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  },
                  "targets": {
                    "jvm": {
                      "bundle_id": "com.example.jvm"
                    }
                  }
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val firstRun = gradleRunner(
            projectDir,
            "generateKayanJvmMainConfig",
            "--configuration-cache",
        ).build()
        val secondRun = gradleRunner(
            projectDir,
            "generateKayanJvmMainConfig",
            "--configuration-cache",
        ).build()

        assertEquals(TaskOutcome.SUCCESS, firstRun.task(":generateKayanJvmMainConfig")?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, secondRun.task(":generateKayanJvmMainConfig")?.outcome)
        assertTrue(firstRun.output.contains("Configuration cache entry stored."))
        assertTrue(secondRun.output.contains("Configuration cache entry reused."))
    }

    @Test
    fun failsOnTypeMismatches() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  },
                  "max_workspace_count": "wrong"
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val result = gradleRunner(projectDir, "generateKayanConfig").buildAndFail()
        assertTrue(result.output.contains("expected int but found string"))
    }

    @Test
    fun generatesCustomTypedPropertiesUsingBuildTimeAdapter() {
        val adapterClasspathEntry = File(
            ReleaseStageAdapter::class.java.protectionDomain.codeSource.location.toURI(),
        ).absolutePath.replace("\\", "\\\\")
        val projectDir = createProject(
            buildScript = buildScript(
                buildscriptBlock = """
                    dependencies {
                        classpath(files("$adapterClasspathEntry"))
                    }
                """.trimIndent(),
                schemaBlock = """
                    custom(
                        jsonKey = "release_stage",
                        propertyName = "RELEASE_STAGE",
                        rawKind = io.kayan.ConfigValueKind.STRING,
                        adapter = "io.kayan.gradle.ReleaseStageAdapter",
                        required = true,
                    )
                """.trimIndent(),
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  },
                  "release_stage": "beta"
                }
            """.trimIndent(),
            commonSource = """
                package sample

                enum class ReleaseStage {
                    BETA,
                    PROD,
                }

                val releaseStage: ReleaseStage = sample.config.KayanConfig.RELEASE_STAGE
            """.trimIndent(),
        )

        gradleRunner(projectDir, "compileKotlinJvm").build()

        val generatedFile = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt")
        val generatedText = generatedFile.readText()
        assertContainsNormalized(
            generatedText,
            "public val RELEASE_STAGE: ReleaseStage = sample.ReleaseStage.BETA",
        )
    }

    @Test
    fun generatesNullableCustomTypedPropertiesWhenAdapterValueIsMissing() {
        val adapterClasspathEntry = File(
            ReleaseStageAdapter::class.java.protectionDomain.codeSource.location.toURI(),
        ).absolutePath.replace("\\", "\\\\")
        val projectDir = createProject(
            buildScript = buildScript(
                buildscriptBlock = """
                    dependencies {
                        classpath(files("$adapterClasspathEntry"))
                    }
                """.trimIndent(),
                schemaBlock = """
                    custom(
                        jsonKey = "release_stage",
                        propertyName = "RELEASE_STAGE",
                        rawKind = io.kayan.ConfigValueKind.STRING,
                        adapter = "io.kayan.gradle.ReleaseStageAdapter",
                        nullable = true,
                    )
                """.trimIndent(),
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  }
                }
            """.trimIndent(),
            commonSource = """
                package sample

                enum class ReleaseStage {
                    BETA,
                    PROD,
                }

                val releaseStage: ReleaseStage? = sample.config.KayanConfig.RELEASE_STAGE
            """.trimIndent(),
        )

        val result = gradleRunner(projectDir, "compileKotlinJvm").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanConfig")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlinJvm")?.outcome)

        val generatedFile = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt")
        assertTrue(generatedFile.exists())
        assertContainsNormalized(
            generatedFile.readText(),
            "public val RELEASE_STAGE: ReleaseStage? = null",
        )
    }

    @Test
    fun reusesConfigurationCacheWhenCustomAdapterComesFromBuildscriptClasspath() {
        val adapterClasspathEntry = File(
            ReleaseStageAdapter::class.java.protectionDomain.codeSource.location.toURI(),
        ).absolutePath.replace("\\", "\\\\")
        val projectDir = createProject(
            buildScript = buildScript(
                buildscriptBlock = """
                    dependencies {
                        classpath(files("$adapterClasspathEntry"))
                    }
                """.trimIndent(),
                schemaBlock = """
                    custom(
                        jsonKey = "release_stage",
                        propertyName = "RELEASE_STAGE",
                        rawKind = io.kayan.ConfigValueKind.STRING,
                        adapter = "io.kayan.gradle.ReleaseStageAdapter",
                        required = true,
                    )
                """.trimIndent(),
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  },
                  "release_stage": "beta"
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val firstRun = gradleRunner(projectDir, "generateKayanConfig", "--configuration-cache").build()
        val secondRun = gradleRunner(projectDir, "generateKayanConfig", "--configuration-cache").build()

        assertEquals(TaskOutcome.SUCCESS, firstRun.task(":generateKayanConfig")?.outcome)
        assertTrue(
            secondRun.task(":generateKayanConfig")?.outcome in setOf(TaskOutcome.SUCCESS, TaskOutcome.UP_TO_DATE),
        )
        assertTrue(firstRun.output.contains("Configuration cache entry stored."))
        assertTrue(secondRun.output.contains("Configuration cache entry reused."))

        val generatedFile = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt")
        assertContainsNormalized(
            generatedFile.readText(),
            "public val RELEASE_STAGE: ReleaseStage = sample.ReleaseStage.BETA",
        )
    }

    @Test
    fun exportsSchemaArtifactsWithoutGeneratingKotlinSource() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  }
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val result = gradleRunner(projectDir, "exportKayanSchema").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":exportKayanSchema")?.outcome)

        val jsonSchemaFile = File(projectDir, "build/generated/kayan/schema/kayan.schema.json")
        val markdownSchemaFile = File(projectDir, "build/generated/kayan/schema/SCHEMA.md")

        assertTrue(jsonSchemaFile.exists())
        assertTrue(markdownSchemaFile.exists())
        assertTrue(jsonSchemaFile.readText().contains("\"required\": [\n    \"flavors\"\n  ]"))
        assertTrue(jsonSchemaFile.readText().contains("\"x-kayan-requiredAfterResolution\": true"))
        assertTrue(
            markdownSchemaFile.readText().contains(
                "Generated Kotlin access point: `sample.config.KayanConfig`.",
            ),
        )
        assertTrue(
            markdownSchemaFile.readText().contains(
                "Keys marked `required` must resolve for the selected flavor and optional target",
            ),
        )
    }

    @Test
    fun exportsPreventOverrideMetadataInSchemaArtifacts() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                """.trimIndent(),
                schemaBlock = """
                    string("api_secret", "API_SECRET", preventOverride = true)
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  },
                  "api_secret": "base-secret"
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val result = gradleRunner(projectDir, "exportKayanSchema").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":exportKayanSchema")?.outcome)

        val jsonSchemaFile = File(projectDir, "build/generated/kayan/schema/kayan.schema.json")
        val markdownSchemaFile = File(projectDir, "build/generated/kayan/schema/SCHEMA.md")

        assertTrue(jsonSchemaFile.readText().contains("\"x-kayan-preventOverride\": true"))
        assertTrue(
            jsonSchemaFile.readText().contains(
                "\"description\": \"Cannot be set in custom config files; only the main config file may define it.\"",
            ),
        )
        assertTrue(
            markdownSchemaFile.readText().contains(
                "Keys marked `preventOverride` can only be defined in the main config file.",
            ),
        )
        assertTrue(
            markdownSchemaFile.readText().contains(
                "| `api_secret` | `API_SECRET` | `string` | No | " +
                    "Cannot be set in custom config files; only the main config file may define it. |",
            ),
        )
    }

    @Test
    fun exportsSchemaToCustomOutputFiles() {
        val projectDir = createProject(
            buildScript = buildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    jsonSchemaOutputFile.set(layout.projectDirectory.file("docs/kayan.schema.json"))
                    markdownSchemaOutputFile.set(layout.projectDirectory.file("docs/kayan-schema.md"))
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  }
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        gradleRunner(projectDir, "exportKayanSchema").build()

        val jsonSchemaFile = File(projectDir, "docs/kayan.schema.json")
        val markdownSchemaFile = File(projectDir, "docs/kayan-schema.md")

        assertTrue(jsonSchemaFile.exists())
        assertTrue(markdownSchemaFile.exists())
        assertTrue(jsonSchemaFile.readText().contains("\"title\": \"Kayan config schema\""))
        assertTrue(
            markdownSchemaFile.readText().contains(
                "| `regional_support_links` | `REGIONAL_SUPPORT_LINKS` | " +
                    "`map<string, array<string>>` | No |",
            ),
        )
    }

    @Test
    fun exportsSchemaWithoutKotlinMultiplatformPlugin() {
        val projectDir = createProject(
            buildScript = """
                plugins {
                    id("io.github.mohamadjaara.kayan")
                }

                repositories {
                    google()
                    mavenCentral()
                }

                kayan {
                    schema {
                        string("bundle_id", "BUNDLE_ID", required = true)
                    }

                    packageName.set("sample.config")
                }
            """.trimIndent(),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  }
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val result = gradleRunner(projectDir, "exportKayanSchema").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":exportKayanSchema")?.outcome)
        assertTrue(File(projectDir, "build/generated/kayan/schema/kayan.schema.json").exists())
        assertTrue(File(projectDir, "build/generated/kayan/schema/SCHEMA.md").exists())
    }

    @Test
    fun generatesConfigForJvmOnlyProject() {
        val projectDir = createProject(
            buildScript = jvmBuildScript(
                kayanBlock = """
                    packageName.set("sample.config")
                    flavor.set("prod")
                """.trimIndent(),
            ),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod",
                      "feature_search_enabled": false
                    }
                  },
                  "brand_name": "Example"
                }
            """.trimIndent(),
            commonSource = """
                package sample

                import sample.config.KayanConfig

                val bundleId: String = KayanConfig.BUNDLE_ID
                val brandName: String? = KayanConfig.BRAND_NAME
            """.trimIndent(),
            sourceDir = "src/main/kotlin",
        )

        val result = gradleRunner(projectDir, "compileKotlin").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateKayanConfig")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":exportKayanSchema")?.outcome)
        val generatedFile = File(projectDir, "build/generated/kayan/kotlin/sample/config/KayanConfig.kt")
        assertTrue(generatedFile.exists())
        assertTrue(generatedFile.readText().contains("public object KayanConfig"))
        assertTrue(generatedFile.readText().contains("public const val BUNDLE_ID: String = \"com.example.prod\""))
    }

    @Test
    fun failsGenerateTaskLazilyWhenNoKotlinPluginIsApplied() {
        val projectDir = createProject(
            buildScript = """
                plugins {
                    id("io.github.mohamadjaara.kayan")
                }

                repositories {
                    google()
                    mavenCentral()
                }

                kayan {
                    schema {
                        string("bundle_id", "BUNDLE_ID", required = true)
                    }

                    packageName.set("sample.config")
                    flavor.set("prod")
                }
            """.trimIndent(),
            baseJson = """
                {
                  "flavors": {
                    "prod": {
                      "bundle_id": "com.example.prod"
                    }
                  }
                }
            """.trimIndent(),
            commonSource = "package sample",
        )

        val result = gradleRunner(projectDir, "generateKayanConfig").buildAndFail()

        assertTrue(result.output.contains("The `io.github.mohamadjaara.kayan` plugin requires one of"))
    }

    private fun createProject(
        buildScript: String,
        baseJson: String,
        commonSource: String,
        customJson: String? = null,
        sourceDir: String = "src/commonMain/kotlin",
        baseFileName: String = "default.json",
        customFileName: String = "custom-overrides.json",
    ): File {
        val projectDir = createTempDirectory(prefix = "kayan-plugin-test").toFile()
        File(projectDir, "settings.gradle.kts").writeText(
            """
                pluginManagement {
                    repositories {
                        gradlePluginPortal()
                        google()
                        mavenCentral()
                    }
                }

                dependencyResolutionManagement {
                    repositories {
                        google()
                        mavenCentral()
                    }
                }

                rootProject.name = "sample"
            """.trimIndent(),
        )
        File(projectDir, "build.gradle.kts").writeText(buildScript)
        File(projectDir, baseFileName).writeText(baseJson)
        customJson?.let { File(projectDir, customFileName).writeText(it) }

        val sourceFile = File(projectDir, "$sourceDir/sample/UseConfig.kt")
        sourceFile.parentFile.mkdirs()
        sourceFile.writeText(commonSource)
        return projectDir
    }

    private fun createProjectForOutputCleanup(): File = createProject(
        buildScript = buildScript(
            kayanBlock = """
                packageName.set("sample.config")
                flavor.set("prod")
            """.trimIndent(),
        ),
        baseJson = """
            {
              "flavors": {
                "prod": {
                  "bundle_id": "com.example.prod"
                }
              }
            }
        """.trimIndent(),
        commonSource = "package sample",
    )

    private fun buildScript(kayanBlock: String, schemaBlock: String = "", buildscriptBlock: String = ""): String = """
        buildscript {
            $buildscriptBlock
        }

        plugins {
            kotlin("multiplatform") version "2.3.21"
            id("io.github.mohamadjaara.kayan")
        }

        repositories {
            google()
            mavenCentral()
        }

        kotlin {
            jvm()
        }

        kayan {
            schema {
                string("bundle_id", "BUNDLE_ID", required = true)
                string("brand_name", "BRAND_NAME")
                boolean("feature_search_enabled", "FEATURE_SEARCH_ENABLED")
                int("max_workspace_count", "MAX_WORKSPACE_COUNT")
                stringList("support_links", "SUPPORT_LINKS")
                stringListMap("regional_support_links", "REGIONAL_SUPPORT_LINKS")
                $schemaBlock
            }

            $kayanBlock
        }
    """.trimIndent()

    private fun jvmBuildScript(kayanBlock: String, schemaBlock: String = ""): String = """
        plugins {
            kotlin("jvm") version "2.3.21"
            id("io.github.mohamadjaara.kayan")
        }

        repositories {
            google()
            mavenCentral()
        }

        kayan {
            schema {
                string("bundle_id", "BUNDLE_ID", required = true)
                string("brand_name", "BRAND_NAME")
                boolean("feature_search_enabled", "FEATURE_SEARCH_ENABLED")
                int("max_workspace_count", "MAX_WORKSPACE_COUNT")
                stringList("support_links", "SUPPORT_LINKS")
                stringListMap("regional_support_links", "REGIONAL_SUPPORT_LINKS")
                $schemaBlock
            }

            $kayanBlock
        }
    """.trimIndent()

    private fun gradleRunner(projectDir: File, vararg tasks: String): GradleRunner =
        kayanGradleRunner(projectDir, *tasks)

    private fun createMultiProject(
        rootBuildScript: String,
        childBuildScript: String,
        sharedConfigJson: String,
        childSource: String,
        childProjectName: String = "feature",
        childSourceDir: String = "src/main/kotlin",
        childExtraSources: Map<String, String> = emptyMap(),
        sharedConfigFileName: String = "shared.json",
    ): File {
        val projectDir = createTempDirectory(prefix = "kayan-plugin-multiproject-test").toFile()
        File(projectDir, "settings.gradle.kts").writeText(
            """
                pluginManagement {
                    repositories {
                        gradlePluginPortal()
                        google()
                        mavenCentral()
                    }
                }

                dependencyResolutionManagement {
                    repositories {
                        google()
                        mavenCentral()
                    }
                }

                rootProject.name = "sample-root"
                include(":$childProjectName")
            """.trimIndent(),
        )
        File(projectDir, "build.gradle.kts").writeText(rootBuildScript)
        File(projectDir, sharedConfigFileName).writeText(sharedConfigJson)

        val childProjectDir = File(projectDir, childProjectName).apply {
            mkdirs()
        }
        File(childProjectDir, "build.gradle.kts").writeText(childBuildScript)

        val sourceFile = File(childProjectDir, "$childSourceDir/sample/UseConfig.kt")
        sourceFile.parentFile.mkdirs()
        sourceFile.writeText(childSource)
        childExtraSources.forEach { (relativePath, content) ->
            val extraSourceFile = File(childProjectDir, relativePath)
            extraSourceFile.parentFile.mkdirs()
            extraSourceFile.writeText(content)
        }
        return projectDir
    }

    private fun assertContainsNormalized(actual: String, expected: String) {
        assertTrue(
            normalizeWhitespace(actual).contains(normalizeWhitespace(expected)),
            "Expected normalized source to contain <$expected>.\nActual:\n$actual",
        )
    }

    private fun normalizeWhitespace(value: String): String = value.replace(Regex("\\s+"), " ").trim()
}
