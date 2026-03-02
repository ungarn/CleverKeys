# HeliBoard Integration Snapshot

This directory contains all changes needed to integrate the CleverKeys neural
swipe-typing engine (`swipetyping-lib`) into a HeliBoard fork.

## Contents

```
heliboard/
├── README.md                            # This file
├── 0001-neural-swipe-integration.patch  # Apply with `git am` or `git apply`
└── src/                                 # Human-readable copies of every changed file
    ├── settings.gradle
    ├── app/
    │   └── build.gradle.kts
    └── app/src/main/java/helium314/keyboard/
        ├── latin/
        │   └── LatinIME.java
        └── latin/touchinputconsumer/
            ├── GestureConsumer.java
            └── NeuralGestureConsumer.kt
```

The `.patch` file is the authoritative artifact. The `src/` tree is a read-only
snapshot for browsing — it is not a buildable module.

The canonical source for `NeuralGestureConsumer.kt` (kept in sync with `src/`) is:
`swipetyping-lib/heliboard-integration/src/main/java/helium314/keyboard/latin/touchinputconsumer/NeuralGestureConsumer.kt`

---

## Applying to a HeliBoard fork

### Option A — `git am` (preserves commit message and authorship)

```bash
cd /path/to/your/HeliBoard-fork
git am /path/to/CleverKeys/heliboard/0001-neural-swipe-integration.patch
```

### Option B — `git apply` (applies changes without creating a commit)

```bash
cd /path/to/your/HeliBoard-fork
git apply /path/to/CleverKeys/heliboard/0001-neural-swipe-integration.patch
```

### Option C — manual reference

Browse `src/` and apply each change by hand if the patch doesn't apply cleanly
(e.g., due to HeliBoard upstream changes since this snapshot was made).

---

## Critical: adjust the swipetyping-lib path

`settings.gradle` references the library using a path relative to the HeliBoard
repo root:

```groovy
project(':swipetyping-lib').projectDir = new File('../CleverKeys/swipetyping-lib')
```

**You must update this path** to match wherever `CleverKeys/swipetyping-lib` lives
on your machine. For example, if both repos are siblings:

```
~/projects/
├── CleverKeys/
└── HeliBoard/           ← '../CleverKeys/swipetyping-lib' works here
```

If they are in different locations, use an absolute path:

```groovy
project(':swipetyping-lib').projectDir = new File('/home/yourname/CleverKeys/swipetyping-lib')
```

---

## What the patch changes

| File | Change |
|---|---|
| `settings.gradle` | Include `:swipetyping-lib` as a local Gradle module |
| `app/build.gradle.kts` | Add `implementation(project(":swipetyping-lib"))` and `noCompress += "onnx"` |
| `GestureConsumer.java` | `protected` constructor; `Context` param in `newInstance()`; delegate to `NeuralGestureConsumer.create()` |
| `NeuralGestureConsumer.kt` | New file — full implementation extending `GestureConsumer`; background ONNX inference; `getNeuralSuggestedWords()` |
| `LatinIME.java` | Pass `this` to `newInstance()`; inject neural results in `onTailBatchInputResultShown()`; `shutdownAll()` in `onDestroy()` |

---

## Assets

The ONNX model files are bundled inside `swipetyping-lib` at:
```
swipetyping-lib/src/main/assets/
```
Android Gradle Plugin merges these automatically when the library is included as a
local module — no manual asset copy is needed for local development builds.

The `noCompress += "onnx"` setting in `app/build.gradle.kts` ensures model files
are stored uncompressed in the APK so they can be memory-mapped at runtime.

---

## Snapshot date

`2026-03-02` — based on HeliBoard commit `da21d779`.
