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
                buildTimeKeys = listOf("ignore_ssl_certificates", "development_api_enabled"),
                flavors = listOf("dev", "beta", "prod"),
            )
        }
    }
}
```

`selector` is the fully qualified name of a `String` or `String?` value visible
in the mapped source set. `keys` are schema JSON keys selected at runtime. Every
conventional target helper and `sourceSet("appleMain", "ios-shared") { ... }`
accept the same block.

- `buildTimeKeys` (optional) are schema JSON keys that may differ across flavors
  but intentionally keep the build flavor's value on this target.
- `flavors` (optional) are the flavors that ship on this target, for example to
  leave out an Android-only flavor. It must include the build flavor. When
  omitted, every configured flavor ships.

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
- Kayan emits a branch only for flavors in `flavors` whose value differs from
  the build flavor's value, sorted by flavor name. If no flavor differs, the key keeps its
  plain value.
- The `else` branch uses the build flavor's value, so an unknown or missing
  runtime flavor falls back to `flavor`.
- Property names and types stay the same. The `expect` declaration in
  `commonMain`, other targets, and keys outside `keys` are unchanged.
- Custom adapter values work the same way, using each flavor's rendered expression.
- If a flavor resolves a listed key to `null` but the shared declaration is
  non-null, generation fails with the key and flavor name.

## Unclassified keys

Every schema key of the target must be classified. Kayan resolves each key for
every flavor in `flavors`:

- Same value in every flavor: the key keeps its plain value, listed or not.
- Different values and listed in `keys`: selected at runtime.
- Different values and listed in `buildTimeKeys`: keeps the build flavor's value.
- Different values and listed in neither: the build fails.

This catches a new flavor-dependent key that would otherwise silently keep the
build flavor's value on this target:

```text
Kayan key 'new_thing_enabled' differs across flavors for target 'ios'
(dev=true, beta=false, prod=false) but is not listed in runtimeFlavor keys or
buildTimeKeys. List it in keys to select it at runtime or in buildTimeKeys to
keep the build flavor's value.
```

Long values are truncated in the message. The check runs in the target's
generation task and in `validateKayanConfig`, so CI catches it without
generating sources.

:::note
Since 1.7.0 the check applies to every `runtimeFlavor(...)` mapping. Before,
unlisted keys silently kept the build flavor's value. List those keys in
`buildTimeKeys` to keep that behavior.
:::

## Selector contract

Each listed property reads the selector once, when `KayanConfig` initializes.
Set the selector before the first access to `KayanConfig` and keep it stable
afterwards. A value that changes later does not update already initialized
properties.

Gradle still resolves `buildValue()` and other build-time decisions for the build
flavor. Do not list keys whose value must match packaging, resources, or other
build outputs.

## Errors

The build fails with the target, selector, and key or flavor in the message if:

- a key in `keys` or `buildTimeKeys` is not in the schema
- a key is in both `keys` and `buildTimeKeys`
- a flavor in `flavors` is not configured, or `flavors` leaves out the build
  flavor
- an entry is blank or listed twice
- the selector is not a qualified Kotlin name such as `com.example.hostFlavor`

:::caution
Keys in `keys` embed every flavor's value in the target binary. Only list
non-sensitive product switches there. Put secrets, URLs, certificate pinning,
and SSL and transport security switches in `buildTimeKeys` so only the build
flavor's value ships.
:::
