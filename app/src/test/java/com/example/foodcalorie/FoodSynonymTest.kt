package com.example.foodcalorie

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 測試同義詞字典：變體名稱應被標準化為主鍵盤裡的標準名稱
 */
class FoodSynonymTest {

    // --- normalizeFoodName unit tests ---

    @Test
    fun `normalizeFoodName maps green apple to apple`() {
        assertEquals("apple", normalizeFoodName("green apple"))
    }

    @Test
    fun `normalizeFoodName maps fuji apple to apple`() {
        assertEquals("apple", normalizeFoodName("fuji apple"))
    }

    @Test
    fun `normalizeFoodName maps chinese green apple to apple`() {
        assertEquals("蘋果", normalizeFoodName("青蘋果"))
    }

    @Test
    fun `normalizeFoodName maps chinese red apple to apple`() {
        assertEquals("蘋果", normalizeFoodName("紅蘋果"))
    }

    @Test
    fun `normalizeFoodName maps plantain to banana`() {
        assertEquals("banana", normalizeFoodName("plantain"))
    }

    @Test
    fun `normalizeFoodName maps chinese french fries variant`() {
        assertEquals("french fries", normalizeFoodName("薯條"))
    }

    @Test
    fun `normalizeFoodName maps sweet potato to potato`() {
        assertEquals("potato", normalizeFoodName("sweet potato"))
    }

    @Test
    fun `normalizeFoodName maps chinese beef cuts to beef`() {
        assertEquals("beef", normalizeFoodName("牛排"))
        assertEquals("beef", normalizeFoodName("牛肋"))
    }

    @Test
    fun `normalizeFoodName is case insensitive for english`() {
        assertEquals("apple", normalizeFoodName("Green Apple"))
        assertEquals("apple", normalizeFoodName("FUJI APPLE"))
    }

    @Test
    fun `normalizeFoodName trims whitespace`() {
        assertEquals("apple", normalizeFoodName("  green apple  "))
    }

    @Test
    fun `findFoodEntity trims whitespace before lookup`() = runTest {
        val mockDb = mockk<AppDatabase>()
        val mockDao = mockk<FoodDao>()

        coEvery { mockDb.foodDao() } returns mockDao
        // DB has canonical entry without surrounding whitespace
        coEvery { mockDao.getFoodCalorie("蘋果 (apple)") } returns FoodEntity("蘋果 (apple)", 52)
        // Whitespace-padded input should NOT need a separate mock entry
        val result = findFoodEntity(mockDb, "  蘋果 (apple)  ", "  蘋果  ")
        assertEquals("蘋果 (apple)", result?.foodName)
        assertEquals(52, result?.calories)
    }

    @Test
    fun `normalizeFoodName passes through canonical keys unchanged`() {
        assertEquals("apple", normalizeFoodName("apple"))
        assertEquals("banana", normalizeFoodName("banana"))
        assertEquals("蘋果", normalizeFoodName("蘋果"))
    }

    @Test
    fun `normalizeFoodName returns original for unknown inputs`() {
        assertEquals("alien_food", normalizeFoodName("alien_food"))
        assertEquals("未來食物", normalizeFoodName("未來食物"))
    }

    // --- findFoodEntity integration with synonym normalization ---
    // 注意：DB 中 foodName 是動態構造的 displayName："中譯 (英文原名)"
    // Stage 0 同義詞標準化場景：當 sanitized 或 displayName 命中同義詞字典時，
    // 用 canonical 名稱作為純 key 去查 DB（因為真實 DB 不會存 variant (variant) 這種 key）

    @Test
    fun `findFoodEntity resolves green apple synonym to apple entry`() = runTest {
        val mockDb = mockk<AppDatabase>()
        val mockDao = mockk<FoodDao>()

        coEvery { mockDb.foodDao() } returns mockDao
        // canonical "apple" 存在於 DB（純 key，雖然 production 不會這樣存，但測試驗證邏輯）
        coEvery { mockDao.getFoodCalorie("apple") } returns FoodEntity("apple", 52)
        coEvery { mockDao.getFoodCalorie("apple (green apple)") } returns null
        coEvery { mockDao.getFoodCalorie("green apple (green apple)") } returns null

        val result = findFoodEntity(mockDb, "green apple (green apple)", "green apple")
        assertEquals("apple", result?.foodName)
        assertEquals(52, result?.calories)
    }

    @Test
    fun `findFoodEntity resolves chinese synonym to chinese canonical entry`() = runTest {
        val mockDb = mockk<AppDatabase>()
        val mockDao = mockk<FoodDao>()

        coEvery { mockDb.foodDao() } returns mockDao
        // production 流程：rawFoodName = "蘋果" → displayName = "蘋果 (蘋果)" → sanitized = "蘋果"
        // 但 rawFoodName = "青蘋果" 時：online translate 不認識 → displayName = "青蘋果"，
        //   sanitized = "青蘋果"（因為 translateFoodName 沒這個 key 會原樣回傳）
        // Stage 0 把 "青蘋果" 標準化為 "蘋果"，查 "蘋果" 這個純 key
        coEvery { mockDao.getFoodCalorie("蘋果") } returns FoodEntity("蘋果", 52)
        coEvery { mockDao.getFoodCalorie("蘋果 (青蘋果)") } returns null
        coEvery { mockDao.getFoodCalorie("青蘋果") } returns null

        val result = findFoodEntity(mockDb, "青蘋果", "青蘋果")
        // Should resolve to canonical Chinese entry
        assertEquals("蘋果", result?.foodName)
        assertEquals(52, result?.calories)
    }

    @Test
    fun `findFoodEntity resolves plantain to banana entry`() = runTest {
        val mockDb = mockk<AppDatabase>()
        val mockDao = mockk<FoodDao>()

        coEvery { mockDb.foodDao() } returns mockDao
        coEvery { mockDao.getFoodCalorie("banana") } returns FoodEntity("banana", 89)
        coEvery { mockDao.getFoodCalorie("banana (plantain)") } returns null
        coEvery { mockDao.getFoodCalorie("plantain") } returns null

        val result = findFoodEntity(mockDb, "plantain", "plantain")
        assertEquals("banana", result?.foodName)
        assertEquals(89, result?.calories)
    }

    @Test
    fun `findFoodEntity falls through to levenshtein when no synonym entry exists`() = runTest {
        val mockDb = mockk<AppDatabase>()
        val mockDao = mockk<FoodDao>()

        coEvery { mockDb.foodDao() } returns mockDao
        // Canonical "apple" missing
        coEvery { mockDao.getFoodCalorie("apple") } returns null
        // No synonym match either — sanitized 原始大小寫保持 ("green apple")
        coEvery { mockDao.getFoodCalorie("apple (green apple)") } returns null
        coEvery { mockDao.getFoodCalorie("Green Apple (green apple)") } returns null
        // Stage A exact miss for the typo case
        coEvery { mockDao.getFoodCalorie("Aple (aple)") } returns null
        coEvery { mockDao.getFoodCalorie("apple (aple)") } returns null
        // 場景：sanitized = "aple" (小 typo，丟了 p)，Levenshtein 應該 fuzzy match 到 "Apple (apple)"
        coEvery { mockDao.getCandidatesByChar("a", "e") } returns listOf(
            FoodEntity("Apple (apple)", 52)
        )

        val result = findFoodEntity(mockDb, "Aple (aple)", "aple")
        // Levenshtein Stage B catches the small typo
        assertEquals("Apple (apple)", result?.foodName)
    }
}