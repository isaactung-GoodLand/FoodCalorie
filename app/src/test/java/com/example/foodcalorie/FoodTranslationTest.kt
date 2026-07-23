package com.example.foodcalorie

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoodTranslationTest {
    @Test
    fun testTranslation() {
        assertEquals("蘋果", translateFoodName("apple"))
        assertEquals("香蕉", translateFoodName("banana"))
        assertEquals("披薩", translateFoodName("pizza"))
        assertEquals("漢堡", translateFoodName("burger"))
        assertEquals("背景", translateFoodName("background"))
        assertEquals("unknown_food", translateFoodName("unknown_food"))
    }

    @Test
    fun testStabilizerConsecutive() {
        val stabilizer = FoodDetectorStabilizer(windowSize = 5, minTriggerCount = 3, minConfidence = 0.35f)

        // 1st frame
        assertNull(stabilizer.onFrame("apple", 0.45f))
        // 2nd frame
        assertNull(stabilizer.onFrame("apple", 0.50f))
        // 3rd frame (should trigger: 3 apples in window, minTriggerCount = 3)
        assertEquals("apple", stabilizer.onFrame("apple", 0.48f))
    }

    @Test
    fun testStabilizerWithJitter() {
        val stabilizer = FoodDetectorStabilizer(windowSize = 5, minTriggerCount = 3, minConfidence = 0.35f)

        // Frame 1: apple
        assertNull(stabilizer.onFrame("apple", 0.45f))
        // Frame 2: apple
        assertNull(stabilizer.onFrame("apple", 0.42f))
        // Frame 3: background (noise)
        assertNull(stabilizer.onFrame("background", 0.10f))
        // Frame 4: apple (should trigger because 3 of the last 4 frames are apple)
        assertEquals("apple", stabilizer.onFrame("apple", 0.48f))
    }

    @Test
    fun testStabilizerClearOnTrigger() {
        val stabilizer = FoodDetectorStabilizer(windowSize = 5, minTriggerCount = 3, minConfidence = 0.35f)

        // Trigger detection
        assertNull(stabilizer.onFrame("banana", 0.50f))
        assertNull(stabilizer.onFrame("banana", 0.55f))
        assertEquals("banana", stabilizer.onFrame("banana", 0.60f)) // Triggered & Cleared

        // Should start fresh, not trigger on the first next frame
        assertNull(stabilizer.onFrame("banana", 0.55f))
    }

    @Test
    fun testStabilizerLowConfidence() {
        val stabilizer = FoodDetectorStabilizer(windowSize = 5, minTriggerCount = 3, minConfidence = 0.35f)

        // Confidence below 0.35f should be treated as background/ignored
        assertNull(stabilizer.onFrame("pizza", 0.30f))
        assertNull(stabilizer.onFrame("pizza", 0.34f))
        assertNull(stabilizer.onFrame("pizza", 0.33f))
        assertNull(stabilizer.onFrame("pizza", 0.31f))
        assertNull(stabilizer.onFrame("pizza", 0.32f))
    }

    @Test
    fun testStabilizerBackground() {
        val stabilizer = FoodDetectorStabilizer(windowSize = 5, minTriggerCount = 3, minConfidence = 0.35f)

        // Background entries should not trigger even if frequent
        assertNull(stabilizer.onFrame("background", 0.95f))
        assertNull(stabilizer.onFrame("background", 0.98f))
        assertNull(stabilizer.onFrame("background", 0.99f))
    }
}
