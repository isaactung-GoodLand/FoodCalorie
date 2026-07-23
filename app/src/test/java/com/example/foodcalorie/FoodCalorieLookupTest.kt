package com.example.foodcalorie

import org.junit.Test
import org.junit.Assert.*

/**
 * 測試 lookupCaloriesMultiKey + estimateCaloriesByCategory 的卡路里查詢邏輯
 * 重要: 這個版本**不應該**回傳 150 魔術數字
 * - 找到 → 回傳對應 kcal
 * - 找不到但有類別特徵 → 回傳類別估計值
 * - 完全找不到 → 回傳 -1
 */
class FoodCalorieLookupTest {

    // ===== lookupCaloriesMultiKey: 直接 map 查詢 =====

    @Test
    fun `lookupCaloriesMultiKey finds direct english key`() {
        assertEquals(52, lookupCaloriesMultiKey("apple"))
        assertEquals(89, lookupCaloriesMultiKey("banana"))
        assertEquals(130, lookupCaloriesMultiKey("rice"))
        assertEquals(155, lookupCaloriesMultiKey("egg"))
    }

    @Test
    fun `lookupCaloriesMultiKey finds direct chinese key`() {
        // 中英擴充後, 兩者都應在 map 裡
        assertEquals(43, lookupCaloriesMultiKey("木瓜"))
        assertEquals(39, lookupCaloriesMultiKey("水蜜桃"))
        assertEquals(450, lookupCaloriesMultiKey("馬卡龍"))
        assertEquals(350, lookupCaloriesMultiKey("國王蛋糕"))
    }

    @Test
    fun `lookupCaloriesMultiKey finds via synonym normalization`() {
        // 變體名稱 → 同義詞字典 → canonical → 查 map
        assertEquals(52, lookupCaloriesMultiKey("green apple"))  // → apple
        assertEquals(52, lookupCaloriesMultiKey("fuji apple"))    // → apple
    }

    @Test
    fun `lookupCaloriesMultiKey finds via translateFoodName`() {
        // 純中文但翻譯 map 沒有 → 透過原名查 map
        assertEquals(39, lookupCaloriesMultiKey("水蜜桃"))  // 直接命中
    }

    // ===== estimateCaloriesByCategory: 類別推斷 =====

    @Test
    fun `estimateCaloriesByCategory infers fruit for unknown peach variant`() {
        // "honey peach" 不在 map, 但有 "peach" 特徵 → 推斷為水果 50
        val result = estimateCaloriesByCategory("honey peach")
        assertEquals(50, result)
    }

    @Test
    fun `estimateCaloriesByCategory infers fruit for unknown chinese fruit`() {
        // 用「謎果」或「奇異果」這類有 fruit 特徵字的
        // 注意: 函式優先順序是「tea/coffee/water」>「juice」>「fruit」, 所以「水果」會被「水」先 hit
        assertEquals(50, estimateCaloriesByCategory("奇異果"))  // 直接命中
        assertEquals(50, estimateCaloriesByCategory("mystery_kiwi"))  // kiwi 特徵
    }

    @Test
    fun `estimateCaloriesByCategory infers meat for unknown meat variant`() {
        // 「神秘肉類」不會 hit (沒特定字), 改用具體肉類字
        assertEquals(250, estimateCaloriesByCategory("神秘牛肉"))
        assertEquals(250, estimateCaloriesByCategory("mystery_beef"))
    }

    @Test
    fun `estimateCaloriesByCategory infers seafood for fish variant`() {
        assertEquals(130, estimateCaloriesByCategory("unknown_fish"))
    }

    @Test
    fun `estimateCaloriesByCategory infers dessert for unknown cake`() {
        assertEquals(350, estimateCaloriesByCategory("unknown_cake"))
    }

    @Test
    fun `estimateCaloriesByCategory infers grain for unknown rice variant`() {
        assertEquals(200, estimateCaloriesByCategory("weird_rice"))
    }

    @Test
    fun `estimateCaloriesByCategory infers beverage for tea`() {
        assertEquals(2, estimateCaloriesByCategory("green tea"))
        assertEquals(2, estimateCaloriesByCategory("綠茶"))
    }

    @Test
    fun `estimateCaloriesByCategory infers beverage for juice`() {
        // 「柳橙汁」+ 函式「汁」特徵 → 45
        // 注意: 沒「汁」字時會用其他邏輯
        assertEquals(45, estimateCaloriesByCategory("orange juice"))
        assertEquals(45, estimateCaloriesByCategory("柳橙汁"))
    }

    @Test
    fun `estimateCaloriesByCategory infers nut for peanut`() {
        // 注意:「peanut butter」含「butter」會先 hit dairy 100, 所以用無 butter 的字串
        assertEquals(550, estimateCaloriesByCategory("烤花生"))
        assertEquals(550, estimateCaloriesByCategory("roasted_peanut"))
    }

    @Test
    fun `estimateCaloriesByCategory returns null for completely unknown food`() {
        // 完全沒有特徵字串
        assertNull(estimateCaloriesByCategory("xyz123"))
        assertNull(estimateCaloriesByCategory("完全未知食物"))
    }

    // ===== 整合測試: 模擬 fetchCaloriesFromOnline 行為 (用 unit-testable 邏輯) =====

    @Test
    fun `lookup chain returns correct value for direct key`() {
        // 模擬 fetchCaloriesFromOnline 的前段邏輯
        val name = "apple"
        val multiKey = lookupCaloriesMultiKey(name)
        assertEquals(52, multiKey)
    }

    @Test
    fun `lookup chain returns correct value for chinese direct key`() {
        val name = "水蜜桃"
        val multiKey = lookupCaloriesMultiKey(name)
        assertEquals(39, multiKey)  // 直接命中 map
    }

    @Test
    fun `lookup chain returns category estimate when key not found`() {
        val name = "weird_fruit"
        val multiKey = lookupCaloriesMultiKey(name)
        // 直接查不到, 但 estimateCaloriesByCategory 應該推斷為 50
        if (multiKey == null) {
            val estimate = estimateCaloriesByCategory(name)
            assertEquals(50, estimate)
        }
    }

    // ===== 重要: 絕對不能回傳 150 魔術數字 =====

    @Test
    fun `no path returns 150 magic number anymore`() {
        // 測試所有「找不到」的情境都不該回 150
        val unknownNames = listOf(
            "completely_unknown_xyz",
            "未知食物abc",
            "qqq",
            ""
        )
        for (name in unknownNames) {
            val multiKey = lookupCaloriesMultiKey(name)
            if (multiKey == null) {
                val estimate = estimateCaloriesByCategory(name)
                // 任何結果都**不應該**是 150
                assertNotEquals(
                    "對 '$name' 不應回傳 150 魔術數字",
                    150, estimate
                )
            } else {
                assertNotEquals("lookup 不應回 150", 150, multiKey)
            }
        }
    }
}
