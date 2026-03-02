package helium314.keyboard.latin.touchinputconsumer;

import helium314.keyboard.keyboard.Keyboard;
import helium314.keyboard.latin.DictionaryFacilitator;
import helium314.keyboard.latin.SuggestedWords;
import helium314.keyboard.latin.common.InputPointers;

import java.util.Locale;

/**
 * Minimal stub of HeliBoard's GestureConsumer class.
 * Exposes only the members accessed by NeuralGestureConsumer.kt.
 * Constructor visibility is protected (as patched) to allow subclassing.
 */
public class GestureConsumer {
    protected GestureConsumer() {}

    public boolean willConsume() { return false; }
    public void onInit(final Locale locale, final Keyboard keyboard) {}
    public void onGestureStarted(final Locale locale, final Keyboard keyboard) {}
    public void onGestureCanceled() {}
    public void onGestureCompleted(final InputPointers inputPointers) {}
    public void onImeSuggestionsProcessed(
            final SuggestedWords suggestedWords,
            final int composingStart,
            final int composingLength,
            final DictionaryFacilitator dictionaryFacilitator) {}
}
