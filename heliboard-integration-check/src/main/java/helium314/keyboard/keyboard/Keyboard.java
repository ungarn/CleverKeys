package helium314.keyboard.keyboard;

import java.util.List;

/**
 * Minimal stub of HeliBoard's Keyboard class.
 * Exposes only the fields accessed by NeuralGestureConsumer.kt.
 * Do not add methods — keep this in sync with NeuralGestureConsumer's actual usage.
 */
public class Keyboard {
    public int mOccupiedWidth;
    public int mOccupiedHeight;
    public List<Key> sortedKeys;
}
