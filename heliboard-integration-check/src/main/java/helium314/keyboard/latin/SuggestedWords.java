package helium314.keyboard.latin;

import java.util.ArrayList;

/**
 * Minimal stub of HeliBoard's SuggestedWords class.
 * Exposes only the constructor, constants, and inner class members
 * accessed by NeuralGestureConsumer.kt.
 */
public class SuggestedWords {
    public static final int INPUT_STYLE_TAIL_BATCH = 3;
    public static final int NOT_A_SEQUENCE_NUMBER  = -1;

    public SuggestedWords(
            final ArrayList<SuggestedWordInfo> suggestedWordInfoList,
            final ArrayList<SuggestedWordInfo> rawSuggestions,
            final SuggestedWordInfo typedWordInfo,
            final boolean typedWordValid,
            final boolean willAutoCorrect,
            final boolean isObsoleteSuggestions,
            final int inputStyle,
            final int sequenceNumber) {}

    public static class SuggestedWordInfo {
        public static final int MAX_SCORE       = Integer.MAX_VALUE;
        public static final int KIND_CORRECTION = 1;
        public static final int NOT_AN_INDEX    = -1;
        public static final int NOT_A_CONFIDENCE = -1;

        public SuggestedWordInfo(
                final String word,
                final String prevWordsContext,
                final int score,
                final int kindAndFlags,
                final Object sourceDict,
                final int indexOfTouchPointOfSecondWord,
                final int autoCommitFirstWordConfidence) {}
    }
}
