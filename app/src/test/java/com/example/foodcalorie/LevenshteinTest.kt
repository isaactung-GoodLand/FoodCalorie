package com.example.foodcalorie

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LevenshteinTest {

    @Test
    fun levenshteinDistance_basic() {
        assertEquals(3, levenshteinDistance("kitten", "sitting"))
    }

    @Test
    fun levenshteinDistance_chinese() {
        assertEquals(1, levenshteinDistance("蘋果", "蘋裹"))
    }

    @Test
    fun exactMatch_returnsExactItem() = runBlocking {
        val mockDao = mockk<FoodDao>()
        val mockDb = mockk<AppDatabase>()
        coEvery { mockDb.foodDao() } returns mockDao

        val exactItem = FoodEntity("蘋果 (apple)", 52)
        coEvery { mockDao.getFoodCalorie("蘋果 (apple)") } returns exactItem

        val result = findFoodEntity(mockDb, "蘋果 (apple)", "蘋果")
        assertEquals(exactItem, result)
    }

    @Test
    fun fuzzyMatch_typoInput_returnsClosest() = runBlocking {
        val mockDao = mockk<FoodDao>()
        val mockDb = mockk<AppDatabase>()
        coEvery { mockDb.foodDao() } returns mockDao

        coEvery { mockDao.getFoodCalorie("蘋裹 (apple)") } returns null
        coEvery { mockDao.getCandidatesByChar("蘋", "裹") } returns listOf(
            FoodEntity("蘋果 (apple)", 52),
            FoodEntity("香蕉 (banana)", 89)
        )

        val result = findFoodEntity(mockDb, "蘋裹 (apple)", "蘋裹")
        assertEquals("蘋果 (apple)", result?.foodName)
        assertEquals(52, result?.calories)
    }

    @Test
    fun fuzzyMatch_caseInsensitive() = runBlocking {
        val mockDao = mockk<FoodDao>()
        val mockDb = mockk<AppDatabase>()
        coEvery { mockDb.foodDao() } returns mockDao

        coEvery { mockDao.getFoodCalorie("apple (apple)") } returns null
        coEvery { mockDao.getCandidatesByChar("a", "e") } returns listOf(
            FoodEntity("Apple (apple)", 52)
        )

        val result = findFoodEntity(mockDb, "apple (apple)", "apple")
        assertEquals("Apple (apple)", result?.foodName)
    }

    @Test
    fun translationMapIntegration() = runBlocking {
        val mockDao = mockk<FoodDao>()
        val mockDb = mockk<AppDatabase>()
        coEvery { mockDb.foodDao() } returns mockDao

        val input = "apple"
        val sanitized = translateFoodName(input)
        assertEquals("蘋果", sanitized)

        coEvery { mockDao.getFoodCalorie("蘋果 (apple)") } returns null
        coEvery { mockDao.getCandidatesByChar("蘋", "果") } returns listOf(
            FoodEntity("蘋果 (apple)", 52)
        )

        val result = findFoodEntity(mockDb, "蘋果 (apple)", sanitized)
        assertEquals("蘋果 (apple)", result?.foodName)
        assertEquals(52, result?.calories)
    }

    @Test
    fun noMatch_thresholdExceeded_returnsNull() = runBlocking {
        val mockDao = mockk<FoodDao>()
        val mockDb = mockk<AppDatabase>()
        coEvery { mockDb.foodDao() } returns mockDao

        coEvery { mockDao.getFoodCalorie("漢 (apple)") } returns null
        coEvery { mockDao.getCandidatesByChar("漢", "漢") } returns listOf(
            FoodEntity("冰淇淋 (ice cream)", 207)
        )

        val result = findFoodEntity(mockDb, "漢 (apple)", "漢")
        assertNull(result)
    }
}
