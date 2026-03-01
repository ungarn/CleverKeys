# HeliBoard Integration Guide

This directory contains the adapter code needed to wire the `swipetyping-lib` ONNX
neural swipe-typing engine into [HeliBoard](https://github.com/Helium314/HeliBoard).

## Files

```
heliboard-integration/
├── README.md                    ← This file (integration checklist)
└── src/main/java/helium314/keyboard/latin/touchinputconsumer/
    └── NeuralGestureConsumer.kt ← Drop-in gesture consumer implementation
```

---

## Step 1 — Add the library dependency

In HeliBoard's `app/build.gradle.kts`:

```kotlin
dependencies {
    // Neural swipe typing (CleverKeys ONNX engine)
    implementation(project(":swipetyping-lib"))  // local module path, OR:
    // implementation("io.cleverkeys:swipetyping-lib:1.0.0")  // if published to Maven
}
```

If including as a local module, add to HeliBoard's `settings.gradle`:
```kotlin
includeBuild("../CleverKeys/swipetyping-lib")  // adjust relative path as needed
```

Also add `noCompress` to HeliBoard's `app/build.gradle.kts` so ONNX model files
are not compressed in the APK (required for memory-mapped loading):

```kotlin
android {
    aaptOptions {
        noCompress("onnx")
    }
}
```

---

## Step 2 — Copy model assets into HeliBoard

The ONNX models and dictionaries must be physically present in HeliBoard's APK.
The symlinks inside `swipetyping-lib/src/main/assets/` are a development
convenience only — **they do not survive APK packaging**.

Copy the following directories from the CleverKeys repo into HeliBoard's assets:

```bash
# Run from the HeliBoard repo root
CLEVERKEYS=../CleverKeys   # adjust path as needed

cp -r "$CLEVERKEYS/src/main/assets/models"       app/src/main/assets/
cp -r "$CLEVERKEYS/src/main/assets/dictionaries" app/src/main/assets/
cp -r "$CLEVERKEYS/src/main/assets/prefix_boosts" app/src/main/assets/
```

Resulting layout in HeliBoard:
```
app/src/main/assets/
├── models/
│   ├── swipe_encoder_android.onnx   (~5 MB)
│   ├── swipe_decoder_android.onnx   (~5 MB)
│   └── tokenizer_config.json
├── dictionaries/
│   ├── en_enhanced.bin
│   └── ...                          (other language dictionaries)
└── prefix_boosts/
    └── ...
```

> **Note on asset size**: The two ONNX models add ~10 MB to the APK.
> If APK size is a concern, keep only the language dictionaries you need.

---

## Step 3 — Copy `NeuralGestureConsumer.kt` into HeliBoard

Copy the file into HeliBoard at the same package path:

```
app/src/main/java/helium314/keyboard/latin/touchinputconsumer/NeuralGestureConsumer.kt
```

No edits are needed — the Context issue has been fixed and the file is ready to use.

---

## Step 4 — Modify `GestureConsumer.newInstance()`

HeliBoard's `GestureConsumer.java` currently returns `NULL_GESTURE_CONSUMER`.
Replace that with `NeuralGestureConsumer.create()`, passing the real IME context:

```java
// In GestureConsumer.java (or wherever newInstance() lives):
public static GestureConsumer newInstance(
        final Context context,           // add this parameter
        final EditorInfo editorInfo,
        final PrivateCommandPerformer commandPerformer,
        final Locale locale,
        final Keyboard keyboard) {

    // Replace: return GestureConsumer.NULL_GESTURE_CONSUMER;
    return NeuralGestureConsumer.create(context, locale, keyboard);
}
```

Update the call site in `LatinIME` to pass `this` (or `getApplicationContext()`)
as the first argument when it calls `GestureConsumer.newInstance(...)`.

> **Why `context.applicationContext`?**
> `NeuralGestureConsumer` stores the Context in the shared `SwipeTypingEngine`
> which lives for the lifetime of the process. Using `applicationContext` avoids
> accidentally retaining a per-window Activity/Service context.

---

## Step 5 — Inject neural suggestions in `LatinIME`

HeliBoard calls `onImeSuggestionsProcessed()` after its own JNI gesture library
finishes. By that time the neural inference (started in `onGestureCompleted`) has
typically already completed. Override or extend that callback to inject results:

```java
// In LatinIME.java:
@Override
public void onImeSuggestionsProcessed(final SuggestedWords suggestedWords,
        final int composingStart, final int composingLength,
        final DictionaryFacilitator dictionaryFacilitator) {

    mGestureConsumer.onImeSuggestionsProcessed(
            suggestedWords, composingStart, composingLength, dictionaryFacilitator);

    // Inject neural results (blocks up to 80 ms; usually already complete)
    if (mGestureConsumer instanceof NeuralGestureConsumer) {
        final List<String> neural =
                ((NeuralGestureConsumer) mGestureConsumer).getNeuralSuggestions();
        if (neural != null && !neural.isEmpty()) {
            showNeuralSuggestions(neural);   // implement this helper — see below
        }
    }
}

/** Build a SuggestedWords from the neural word list and display it. */
private void showNeuralSuggestions(List<String> words) {
    final ArrayList<SuggestedWordInfo> infos = new ArrayList<>();
    for (int i = 0; i < words.size(); i++) {
        infos.add(new SuggestedWordInfo(
                words.get(i),
                "" /* prevWordsContext */,
                SuggestedWordInfo.MAX_SCORE - i,
                SuggestedWordInfo.KIND_PREDICTION,
                null /* sourceDict */,
                SuggestedWordInfo.NOT_AN_INDEX,
                SuggestedWordInfo.NOT_A_CONFIDENCE));
    }
    final SuggestedWords suggested = new SuggestedWords(
            infos, null, null, false, false, false,
            SuggestedWords.INPUT_STYLE_TAIL_BATCH);
    mHandler.post(() -> mKeyboardSwitcher.getSuggestionStripView().setSuggestions(
            suggested, /* rtlSubtype= */ false));
}
```

---

## Step 6 — Clean up on session end

```java
// In LatinIME.onFinishInputView():
if (mGestureConsumer instanceof NeuralGestureConsumer) {
    ((NeuralGestureConsumer) mGestureConsumer).shutdown();  // cancel in-flight prediction
}

// In LatinIME.onDestroy():
NeuralGestureConsumer.shutdownAll();  // release ONNX engine + background thread
```

---

## Coordinate Normalization

The ONNX model was trained with touch coordinates normalized to `[0, 1]` over the
QWERTY key area (Q-row top → M-row bottom). `NeuralGestureConsumer.buildLayoutConfig()`
derives those bounds automatically from the positions of HeliBoard's `'q'` and `'m'`
`Key` objects.

**Standard QWERTY layouts work without any configuration.**
Non-QWERTY layouts (Dvorak, Colemak, phone-style) will fall back to an estimated
bound covering the top 75% of the keyboard — predictions may be less accurate.
Model retraining on the target layout would be required for full accuracy there.

---

## Architecture Diagram

```
HeliBoard touch events (MotionEvent)
         │
         ▼
  KeyboardView.onTouchEvent()
         │
         ▼ (gesture completed)
  LatinIME.onEndBatchInput(InputPointers)
         │
         ├──► mInputLogic.onEndBatchInput()    [HeliBoard's existing JNI path]
         │
         └──► NeuralGestureConsumer
               .onGestureCompleted(InputPointers)
                       │  [background thread — HeliBoard-NeuralSwipe]
                       ▼
              InputPointers → SwipePath
                       │
                       ▼
              swipeEngine.predict(SwipePath)
              ┌─────────────────────────────┐
              │ SwipeTrajectoryProcessor    │ normalize + resample
              │ EncoderWrapper (ONNX)       │ trajectory → memory
              │ BeamSearchEngine            │ memory → token sequence
              │ DecoderWrapper (ONNX)       │ tokens → word logits
              │ PredictionPostProcessor     │ rank + filter
              └─────────────────────────────┘
                       │
                       ▼
              latestPredictions (AtomicReference)
                       │
  LatinIME.onImeSuggestionsProcessed()
         │
         └──► NeuralGestureConsumer.getNeuralSuggestions()
                       │  (waits up to 80 ms for inference)
                       ▼
              LatinIME.showNeuralSuggestions()
                       │
                       ▼
              HeliBoard suggestion strip
```

---

## Checklist

- [ ] `swipetyping-lib` added as Gradle dependency
- [ ] `aaptOptions { noCompress("onnx") }` added to HeliBoard `build.gradle`
- [ ] ONNX models & dictionaries copied into `app/src/main/assets/`
- [ ] `NeuralGestureConsumer.kt` copied into HeliBoard
- [ ] `GestureConsumer.newInstance()` passes real `Context` and returns `NeuralGestureConsumer`
- [ ] `LatinIME.onImeSuggestionsProcessed()` injects neural suggestions
- [ ] `NeuralGestureConsumer.shutdown()` called in `onFinishInputView()`
- [ ] `NeuralGestureConsumer.shutdownAll()` called in `onDestroy()`
