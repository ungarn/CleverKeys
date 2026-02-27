# HeliBoard Integration Guide

This directory contains the files needed to integrate the `swipetyping-lib` ONNX
neural swipe-typing engine into [HeliBoard](https://github.com/Helium314/HeliBoard).

## Files

```
heliboard-integration/
├── README.md                    ← This file
├── gradle-setup.md              ← Dependency configuration
└── src/main/java/helium314/keyboard/latin/touchinputconsumer/
    └── NeuralGestureConsumer.kt ← Drop-in gesture consumer implementation
```

---

## Step 1 — Add the library dependency

In HeliBoard's `app/build.gradle.kts`, add:

```kotlin
dependencies {
    // Neural swipe typing (CleverKeys ONNX engine)
    implementation(project(":swipetyping-lib"))  // local module, or:
    // implementation("io.cleverkeys:swipetyping-lib:1.0.0")  // from Maven
}
```

If including as a local module, also add to HeliBoard's `settings.gradle`:
```kotlin
includeBuild("../CleverKeys/swipetyping-lib")  // adjust path as needed
```

---

## Step 2 — Copy `NeuralGestureConsumer.kt`

Copy `src/.../NeuralGestureConsumer.kt` into HeliBoard at the same path:
```
app/src/main/java/helium314/keyboard/latin/touchinputconsumer/NeuralGestureConsumer.kt
```

**Fix the Context reference**: The file contains a placeholder for obtaining a `Context`.
Replace it with HeliBoard's actual application context:

```kotlin
// In NeuralGestureConsumer.companion.create(), replace:
val ctx = keyboard.javaClass.classLoader?.let { null }

// With (add a Context parameter to create()):
fun create(context: Context, locale: Locale, keyboard: Keyboard): NeuralGestureConsumer
```

---

## Step 3 — Modify `GestureConsumer.java`

Change `newInstance()` to return a `NeuralGestureConsumer` instead of `NULL_GESTURE_CONSUMER`:

```java
// In GestureConsumer.java:
public static GestureConsumer newInstance(
        final EditorInfo editorInfo, final PrivateCommandPerformer commandPerformer,
        final Locale locale, final Keyboard keyboard) {
    // Original: return GestureConsumer.NULL_GESTURE_CONSUMER;
    return NeuralGestureConsumerWrapper.createIfAvailable(locale, keyboard);
}
```

Or more directly in Kotlin — replace `GestureConsumer` with a Kotlin sealed class:

```kotlin
// GestureConsumer.newInstance() replacement:
fun newInstance(locale: Locale, keyboard: Keyboard, context: Context): GestureConsumer =
    try {
        NeuralGestureConsumer.create(context, locale, keyboard)
    } catch (e: NoClassDefFoundError) {
        NullGestureConsumer  // swipetyping-lib not on classpath
    }
```

---

## Step 4 — Wire suggestions into `LatinIME`

HeliBoard calls `onImeSuggestionsProcessed()` after its own JNI gesture library finishes.
Use that hook to inject neural results:

```java
// In LatinIME.java, after line 1441 (onImeSuggestionsProcessed):
@Override
public void onImeSuggestionsProcessed(final SuggestedWords suggestedWords,
        final int composingStart, final int composingLength,
        final DictionaryFacilitator dictionaryFacilitator) {
    mGestureConsumer.onImeSuggestionsProcessed(suggestedWords, composingStart,
            composingLength, dictionaryFacilitator);

    // Inject neural suggestions if available
    if (mGestureConsumer instanceof NeuralGestureConsumer) {
        List<String> neural = ((NeuralGestureConsumer) mGestureConsumer).getNeuralSuggestions();
        if (neural != null && !neural.isEmpty()) {
            // Build SuggestedWords from neural list and display
            showNeuralSuggestions(neural);
        }
    }
}
```

---

## Step 5 — Call `shutdown()` on cleanup

```java
// In LatinIME.onFinishInputView() or onDestroy():
if (mGestureConsumer instanceof NeuralGestureConsumer) {
    ((NeuralGestureConsumer) mGestureConsumer).shutdown();
}
```

---

## Coordinate Normalization Notes

The ONNX model was trained with touch coordinates normalized to `[0, 1]` over the QWERTY
key area. `NeuralGestureConsumer.buildLayoutConfig()` extracts this automatically from
HeliBoard's `Key` objects by locating 'q' (top row) and 'm' (bottom alpha row).

**Standard QWERTY layouts work without modification.** Non-QWERTY layouts or unusual
keyboard geometries may produce degraded predictions; model retraining would be required.

---

## Architecture Diagram

```
HeliBoard touch events (MotionEvent)
         │
         ▼
  KeyboardView.onTouchEvent()
         │
         ▼ (batch input started/completed)
  LatinIME.onEndBatchInput(InputPointers)
         │
         ├──► mInputLogic.onEndBatchInput()  [HeliBoard's existing JNI path]
         │
         └──► mGestureConsumer.onGestureCompleted(InputPointers)
                       │
                       ▼  [background thread]
              InputPointers → SwipePath
                       │
                       ▼
              swipeEngine.predict(SwipePath)
                       │
                   ONNX model
              ┌────────────────┐
              │ EncoderWrapper │ trajectory → memory
              │ BeamSearchEngine│ memory → tokens
              │ DecoderWrapper │ tokens → words
              └────────────────┘
                       │
                       ▼
              NeuralGestureConsumer.getNeuralSuggestions()
                       │
                       ▼
              LatinIME.showNeuralSuggestions()
                       │
                       ▼
              HeliBoard suggestion strip
```
