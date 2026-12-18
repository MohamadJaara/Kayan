---
title: Runtime flavor selection
description: Select target-specific values for listed keys from a runtime flavor string.
---

Use runtime flavor selection when a target ships one binary for every app
flavor, for example a single iOS framework embedded in dev, beta, and prod apps.
Normally the build flavor decides every value for that target, even though the
app only learns its flavor at runtime. For selected keys, a
[target mapping](../target-specific-generation/) can defer the choice to runtime.

## Configuration

Runtime flavor selection is experimental and configured per target mapping:

```kotlin
@file:OptIn(io.kayan.gradle.ExperimentalKayanGenerationApi::class)

kayan {
    packageName.set("sample.generated")
    flavor.set("prod")

    targets {
        android()
        ios {
            runtimeFlavor(
                selector = "com.example.buildconfig.hostFlavor",
                keys = listOf("search_enabled", "read_receipts_enabled"),
            )
        }
    }
}
```

`selector` is the fully qualified name of a `String` or `String?` value visible
in the mapped source set. `keys` are schema JSON keys. Every conventional target
helper and `sourceSet("appleMain", "ios-shared") { ... }` accept the same block.

Kayan imports the selector under an alias that cannot clash with generated
property names, and generates each listed key as a `when` over it:

```kotlin
import com.example.buildconfig.hostFlavor as kayanRuntimeFlavor

public actual object KayanConfig {
    public actual val SEARCH_ENABLED: Boolean = when (kayanRuntimeFlavor) {
        "dev" -> true
        else -> false
    }
}
```

## Resolution rules

- Each flavor resolves with the same precedence as the target itself, including
  target overlays and the custom config file. See [Resolution order](../resolution-order/).
- Kayan emits a branch only for flavors whose value differs from the build
  flavor's value, sorted by flavor name. If no flavor differs, the key keeps its
  plain value.
- The `else` branch uses the build flavor's value, so an unknown or missing
  runtime flavor falls back to `flavor`.
- Property names and types stay the same. The `expect` declaration in
  `commonMain`, other targets, and unlisted keys are unchanged.
- Custom adapter values work the same way, using each flavor's rendered expression.
- If a flavor resolves a listed key to `null` but the shared declaration is
  non-null, generation fails with the key and flavor name.

## Selector contract

Each listed property reads the selector once, when `KayanConfig` initializes.
Set the selector before the first access to `KayanConfig` and keep it stable
afterwards. A value that changes later does not update already initialized
properties.

Gradle still resolves `buildValue()` and other build-time decisions for the build
flavor. Do not list keys whose value must match packaging, resources, or other
build outputs.

## Errors

The build fails with the target, selector, and key in the message if a listed
key is not in the schema, a key is listed twice, or the selector is not a
qualified Kotlin name such as `com.example.hostFlavor`.

:::caution
Listed keys embed every flavor's value in the target binary. Only list
non-sensitive product switches. Never list secrets, URLs, certificate pinning,
or SSL and transport security switches.
:::
