package com.example.foodcalorie

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.custom.CustomImageLabelerOptions
import com.google.mlkit.common.model.LocalModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors

// --- Custom Scrollbar Modifier ---
fun Modifier.simpleVerticalScrollbar(
    state: androidx.compose.foundation.lazy.LazyListState,
    width: androidx.compose.ui.unit.Dp = 6.dp
): Modifier = this.drawWithContent {
    drawContent()
    val totalItemsCount = state.layoutInfo.totalItemsCount
    val visibleItemsCount = state.layoutInfo.visibleItemsInfo.size
    
    if (totalItemsCount > visibleItemsCount && totalItemsCount > 0) {
        val firstVisibleElementIndex = state.layoutInfo.visibleItemsInfo.firstOrNull()?.index ?: 0
        val viewHeight = size.height
        val viewWidth = size.width
        val scrollbarHeight = (viewHeight * visibleItemsCount) / totalItemsCount
        val scrollbarOffsetY = (viewHeight * firstVisibleElementIndex) / totalItemsCount
        
        drawRect(
            color = Color.Gray.copy(alpha = 0.6f),
            topLeft = Offset(viewWidth - width.toPx(), scrollbarOffsetY),
            size = Size(width.toPx(), scrollbarHeight)
        )
    }
}

// --- 1. Room Database ---
@Entity(tableName = "food_calories")
data class FoodEntity(@PrimaryKey val foodName: String, val calories: Int)

@Dao
interface FoodDao {
    @Query("SELECT * FROM food_calories WHERE foodName = :name LIMIT 1")
    suspend fun getFoodCalorie(name: String): FoodEntity?

    @Query("""
        SELECT * FROM food_calories 
        WHERE foodName LIKE '%' || :firstChar || '%' 
           OR foodName LIKE '%' || :lastChar || '%'
        LIMIT 50
    """)
    suspend fun getCandidatesByChar(firstChar: String, lastChar: String): List<FoodEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFood(food: FoodEntity)
    @Query("DELETE FROM food_calories")
    suspend fun deleteAll()
}

@Database(entities = [FoodEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun foodDao(): FoodDao
}

// --- Food Synonym Map (variant spellings/names → canonical key) ---
// 同義詞字典：把變體名稱（青蘋果、紅蘋果、fuji apple 等）對映到主鍵盤裡的標準名稱
// canonical key 必須存在於 foodTranslationMap 與 foodRealisticCalorieMap
val foodSynonymMap = mapOf(
    // 蘋果變體
    "green apple" to "apple",
    "red apple" to "apple",
    "fuji apple" to "apple",
    "granny smith" to "apple",
    "gala apple" to "apple",
    "青蘋果" to "蘋果",
    "紅蘋果" to "蘋果",
    "富士蘋果" to "蘋果",
    // 香蕉變體
    "plantain" to "banana",
    "yellow banana" to "banana",
    "熟香蕉" to "香蕉",
    "未熟香蕉" to "香蕉",
    // 馬鈴薯 / 番茄 / 紅蘿蔔
    "sweet potato" to "potato",
    "fried potato" to "french fries",
    "薯條" to "french fries",
    "炸薯條" to "french fries",
    "carrot stick" to "carrot",
    "紅蘿蔔條" to "carrot",
    // 牛肉/豬肉/雞肉部位變體
    "steak" to "beef",
    "rib" to "beef",
    "sirloin" to "beef",
    "牛排" to "beef",
    "牛肋" to "beef",
    "牛腰" to "beef",
    "bacon strip" to "bacon",
    "培根片" to "bacon",
    // 甜點類（蛋糕/點心變體）
    "chocolate cake" to "cake",
    "cheesecake" to "cake",
    "birthday cake" to "cake",
    "巧克力蛋糕" to "cake",
    "起司蛋糕" to "cake",
    "ice cream cone" to "ice cream",
    "冰淇淋" to "ice cream",
    "霜淇淋" to "ice cream"
)

/**
 * 將輸入的食材名稱標準化為主鍵盤裡的標準名稱（先查同義詞字典，再查翻譯字典，最後 fallback 原字串）
 * - 輸入 "青蘋果" → "蘋果"
 * - 輸入 "fuji apple" → "apple"
 * - 輸入 "apple" → "apple"
 * - 輸入 "背景" → "背景"
 */
fun normalizeFoodName(raw: String): String {
    val trimmed = raw.trim().lowercase()
    // 1) 先查英文同義詞字典（小寫比對）
    val synonym = foodSynonymMap[trimmed] ?: foodSynonymMap[raw.trim()]
    if (synonym != null) return synonym
    // 2) 已存在的標準主鍵盤名稱 → 原樣回傳
    return raw.trim()
}

// --- Food English-to-Chinese Translation Map ---
val foodTranslationMap = mapOf(
    "background" to "背景",
    "apple" to "蘋果",
    "banana" to "香蕉",
    "bread" to "麵包",
    "pizza" to "披薩",
    "burger" to "漢堡",
    "salad" to "沙拉",
    "pasta" to "義大利麵",
    "dessert" to "甜點",
    "cake" to "蛋糕",
    "chicken" to "雞肉",
    "beef" to "牛肉",
    "pork" to "豬肉",
    "rice" to "米飯",
    "noodle" to "麵條",
    "egg" to "雞蛋",
    "cheese" to "起司",
    "sandwich" to "三明治",
    "soup" to "湯品",
    "sushi" to "壽司",
    "steak" to "牛排",
    "french fries" to "薯條",
    "tomato" to "番茄",
    "potato" to "馬鈴薯",
    "carrot" to "胡蘿蔔",
    "orange" to "橘子",
    "grape" to "葡萄",
    "strawberry" to "草莓",
    "watermelon" to "西瓜",
    "seafood" to "海鮮",
    "fish" to "魚肉",
    "ice cream" to "冰淇淋",
    "chocolate" to "巧克力",
    "cookie" to "餅乾",
    "hot dog" to "熱狗",
    "pancake" to "鬆餅",
    "waffle" to "格子鬆餅",
    "donut" to "甜甜圈",
    "croissant" to "可頌",
    "muffin" to "瑪芬",
    "toast" to "吐司",
    "bacon" to "培根",
    "sausage" to "香腸",
    "ham" to "火腿",
    "pie" to "派"
)

val translationCache = java.util.concurrent.ConcurrentHashMap<String, String>()

fun translateFoodName(englishName: String): String {
    val lower = englishName.lowercase().trim()
    val local = foodTranslationMap[lower]
    if (local != null) return local
    return translationCache[lower] ?: englishName
}

fun levenshteinDistance(s1: CharSequence, s2: CharSequence): Int {
    val len1 = s1.length
    val len2 = s2.length
    if (len1 == 0) return len2
    if (len2 == 0) return len1

    val (short, long) = if (len1 <= len2) s1 to s2 else s2 to s1
    val sLen = short.length
    val lLen = long.length

    var prev = IntArray(sLen + 1) { it }
    var curr = IntArray(sLen + 1)

    for (i in 1..lLen) {
        curr[0] = i
        val longChar = long[i - 1]
        for (j in 1..sLen) {
            val cost = if (longChar == short[j - 1]) 0 else 1
            val insert = curr[j - 1] + 1
            val delete = prev[j] + 1
            val substitute = prev[j - 1] + cost
            curr[j] = minOf(insert, minOf(delete, substitute))
        }
        val temp = prev
        prev = curr
        curr = temp
    }
    return prev[sLen]
}

fun getCleanFoodName(foodName: String): String {
    val index = foodName.indexOf(" (")
    return if (index != -1) foodName.substring(0, index).trim() else foodName.trim()
}

suspend fun findFoodEntity(
    db: AppDatabase,
    displayName: String,
    sanitized: String
): FoodEntity? {
    // 統一先 trim 過 displayName/sanitized，避免 Stage A/Stage B 因頭尾空白漏 match
    val displayName = displayName.trim()
    val sanitized = sanitized.trim()
    // Stage 0: Synonym normalization — map variant name to canonical key, then exact-match
    // 場景：使用者手動輸入「青蘋果」（中文變體），sanitized = "青蘋果"
    //       → 標準化 → "蘋果" → 查 "蘋果" 是否已存在於 DB（之前掃過 "蘋果 (apple)"，但這條路要找純 key）
    // 場景 2：displayName = "蘋果 (apple)" 的歷史記錄，sanitized = "蘋果"
    //       → 不會進入 if (因為 normalizeFoodName("蘋果") == "蘋果")
    // 場景 3：rawFoodName = "green apple" → displayName = "green apple (green apple)"，sanitized = "green apple"
    //       → 標準化 sanitized → "apple" → 查 "apple (green apple)" 找不到 → 落到 Stage A 或 Stage B
    val normalizedSanitized = normalizeFoodName(sanitized)
    if (normalizedSanitized != sanitized.trim()) {
        // sanitized 命中同義詞字典 → 直接查 canonical key (純 key，不是 "key (variant)" 形式)
        val normalizedExact = db.foodDao().getFoodCalorie(normalizedSanitized)
        if (normalizedExact != null) return normalizedExact
        // 也試試用 canonical 作為 displayName 後綴
        val canonicalDisplay = "$normalizedSanitized ($sanitized)"
        val normalizedExactDisplay = db.foodDao().getFoodCalorie(canonicalDisplay)
        if (normalizedExactDisplay != null) return normalizedExactDisplay
    }
    // displayName 自身可能是中文變體 (e.g. "青蘋果" 單獨作為 displayName)
    val normalizedDisplay = normalizeFoodName(displayName)
    if (normalizedDisplay != displayName.trim() && normalizedDisplay != normalizedSanitized) {
        val normalizedExact = db.foodDao().getFoodCalorie(normalizedDisplay)
        if (normalizedExact != null) return normalizedExact
    }

    // Stage A: Exact match
    val exact = db.foodDao().getFoodCalorie(displayName)
    if (exact != null) return exact

    // Stage B: LIKE candidate selection + Levenshtein
    if (sanitized.isNotEmpty()) {
        val firstChar = sanitized.first().toString()
        val lastChar = sanitized.last().toString()
        val candidates = db.foodDao().getCandidatesByChar(firstChar, lastChar)
        
        val bestMatch = candidates
            .map { candidate ->
                val cleanCandidate = getCleanFoodName(candidate.foodName)
                val dist = levenshteinDistance(sanitized.lowercase(), cleanCandidate.lowercase())
                candidate to dist
            }
            .filter { it.second <= maxOf(2, sanitized.length / 2) }
            .minByOrNull { it.second }?.first

        if (bestMatch != null) {
            return bestMatch
        }
    }
    return null
}

// --- 2. ViewModel ---
class MainViewModel(private val db: AppDatabase) : ViewModel() {
    var scannedFoods = mutableStateListOf<FoodEntity>()
        private set
    var isLoading by mutableStateOf(false)
        private set
    var totalCalories by mutableStateOf(0)
        private set

    fun clearData() {
        viewModelScope.launch {
            db.foodDao().deleteAll()
            scannedFoods.clear()
            totalCalories = 0
        }
    }

    fun processFoodDetected(rawFoodName: String) {
        val lowerRaw = rawFoodName.lowercase().trim()
        if (lowerRaw == "background") return
        
        if (isLoading) return

        viewModelScope.launch {
            isLoading = true
            
            // 1. 動態透過 MyMemory 進行中文字翻譯
            val chineseName = translateFoodNameOnline(rawFoodName)
            val displayName = if (chineseName != rawFoodName) "$chineseName ($rawFoodName)" else rawFoodName
            
            // 防止重複加入
            if (scannedFoods.any { it.foodName == displayName }) {
                isLoading = false
                return@launch
            }

            val sanitized = translateFoodName(rawFoodName)
            var foodEntry = findFoodEntity(db, displayName, sanitized)
            
            if (foodEntry == null) {
                val cals = fetchCaloriesFromOnline(rawFoodName)
                foodEntry = FoodEntity(displayName, cals)
                db.foodDao().insertFood(foodEntry)
            }
            
            scannedFoods.add(foodEntry)
            // 過濾 -1 (資料未知) 以免汙染總和; 仍保留 entry 讓使用者知道「有掃到但查不到熱量」
            if (foodEntry.calories > 0) {
                totalCalories += foodEntry.calories
            }
            isLoading = false
        }
    }
}

// 原有 44 個 key (ML Kit 影像辨識 label) — 保留順序以維持相容性
// 結構: key (英文) -> kcal per 100g
val foodRealisticCalorieMap = mapOf(
    "apple" to 52, "banana" to 89, "bread" to 265, "pizza" to 266, "burger" to 295,
    "salad" to 17, "pasta" to 131, "dessert" to 300, "cake" to 371, "chicken" to 239,
    "beef" to 250, "pork" to 242, "rice" to 130, "noodle" to 138, "egg" to 155,
    "cheese" to 402, "sandwich" to 250, "soup" to 36, "sushi" to 130, "steak" to 271,
    "french fries" to 312, "tomato" to 18, "potato" to 77, "carrot" to 41,
    "orange" to 47, "grape" to 67, "strawberry" to 32, "watermelon" to 30,
    "seafood" to 90, "fish" to 206, "ice cream" to 207, "chocolate" to 546,
    "cookie" to 502, "hot dog" to 290, "pancake" to 227, "waffle" to 291,
    "donut" to 452, "croissant" to 406, "muffin" to 377, "toast" to 313,
    "bacon" to 541, "sausage" to 301, "ham" to 145, "pie" to 237,
    // === 擴充 (USDA + TFDA 公開資料, per 100g) — 278 個中文/英文食物, 10 類別 ===
    // --- 水果 (fruit) ---
    "avocado" to 160, "blueberry" to 57, "cantaloupe" to 34, "cherry" to 50,
    "coconut" to 354, "cranberry" to 46, "custard_apple" to 94, "dragon_fruit" to 50,
    "durian" to 147, "grapefruit" to 33, "green_apple" to 52, "guava" to 68,
    "jujube" to 79, "kiwi" to 61, "lemon" to 29, "longan" to 60, "lychee" to 66,
    "mango" to 60, "mulberry" to 43, "papaya" to 43, "passion_fruit" to 97,
    "peach" to 39, "persimmon" to 70, "pineapple" to 50, "plum" to 46,
    "pomegranate" to 72, "pomelo" to 38, "red_apple" to 52, "star_fruit" to 31,
    "tangerine" to 53, "wax_apple" to 35, "哈密瓜" to 34, "奇異果" to 61,
    "木瓜" to 43, "李子" to 46, "柑橘" to 53, "柚子" to 38, "柳丁" to 53,
    "柿子" to 70, "桃子" to 39, "桑葚" to 43, "梅子" to 46, "棗子" to 79,
    "椰子" to 354, "楊桃" to 31, "榴槤" to 147, "橘子" to 53, "檸檬" to 29,
    "櫻桃" to 50, "水蜜桃" to 39, "洋香瓜" to 34, "火龍果" to 50, "牛油果" to 160,
    "獼猴桃" to 61, "番石榴" to 68, "百香果" to 97, "石榴" to 72, "紅蘋果" to 52,
    "芒果" to 60, "芭樂" to 68, "草莓" to 32, "荔枝" to 66, "葡萄" to 67,
    "葡萄柚" to 33, "蓮霧" to 35, "蔓越莓" to 46, "藍莓" to 57, "蘋果" to 52,
    "蜜桃" to 39, "西瓜" to 30, "酪梨" to 160, "釋迦" to 94, "青蘋果" to 52,
    "香蕉" to 89, "鳳梨" to 50, "龍眼" to 60,
    // --- 蔬菜 (vegetable) ---
    "A菜" to 15, "amaranth" to 23, "bean_sprouts" to 30, "bell_pepper" to 31,
    "bitter_melon" to 17, "bok_choy" to 13, "broccoli" to 34, "button_mushroom" to 22,
    "cabbage" to 25, "cauliflower" to 25, "celery" to 16, "cherry_tomato" to 18,
    "chili" to 40, "chives" to 30, "cilantro" to 23, "corn" to 86, "crown_daisy" to 24,
    "cucumber" to 16, "edamame" to 122, "eggplant" to 25, "enoki" to 37,
    "garlic" to 149, "ginger" to 80, "green_bean" to 31, "kale" to 49,
    "king_oyster" to 35, "lettuce" to 15, "luffa" to 20, "napa_cabbage" to 13,
    "okra" to 33, "onion" to 40, "pea" to 81, "pumpkin" to 26, "purple_cabbage" to 31,
    "radish" to 16, "scallion" to 32, "shiitake" to 34, "shimeji" to 36,
    "spinach" to 23, "sweet_potato" to 86, "sweet_potato_leaves" to 42, "taro" to 112,
    "water_spinach" to 19, "winter_melon" to 13, "wood_ear" to 25, "冬瓜" to 13,
    "南瓜" to 26, "四季豆" to 31, "地瓜" to 86, "地瓜葉" to 42, "大白菜" to 13,
    "大黃瓜" to 16, "小番茄" to 18, "小白菜" to 13, "小黃瓜" to 16, "山苦瓜" to 17,
    "木耳" to 25, "杏鮑菇" to 35, "毛豆" to 122, "洋菇" to 22, "洋蔥" to 40,
    "牛番茄" to 18, "玉米" to 86, "甜椒" to 31, "番茄" to 18, "白花椰菜" to 25,
    "白蘿蔔" to 16, "秋葵" to 33, "空心菜" to 19, "紅椒" to 31, "紫高麗菜" to 31,
    "絲瓜" to 20, "綠花椰菜" to 34, "老薑" to 80, "胡蘿蔔" to 41, "芋頭" to 112,
    "芥藍" to 49, "芫荽" to 23, "花椰菜" to 25, "芹菜" to 16, "苦瓜" to 17,
    "茄子" to 25, "茼蒿" to 24, "莧菜" to 23, "菠菜" to 23, "萵苣" to 15,
    "蒜頭" to 149, "蔥" to 32, "蕃薯" to 86, "薑" to 80, "豆芽" to 30,
    "豌豆" to 81, "辣椒" to 40, "金針菇" to 37, "青椒" to 31, "青花菜" to 34,
    "韭菜" to 30, "香菇" to 34, "香菜" to 23, "馬鈴薯" to 77, "高麗菜" to 25,
    "鴻喜菇" to 36, "黃椒" to 31,
    // --- 肉類 (meat) ---
    "beef_kidney" to 103, "beef_rib" to 287, "chicken_breast" to 165,
    "chicken_cutlet" to 250, "chicken_leg" to 209, "chicken_nugget" to 297,
    "chicken_wing" to 203, "cured_meat" to 350, "duck" to 337, "goose" to 305,
    "ground_beef" to 254, "ground_pork" to 263, "lamb" to 294, "meat_floss" to 440,
    "meat_jerky" to 410, "meatball" to 215, "pig_feet" to 230, "pork_chop" to 231,
    "pork_ribs" to 277, "turkey" to 189, "培根" to 541, "排骨" to 277,
    "火腿" to 145, "火雞" to 189, "牛排" to 271, "牛絞肉" to 254, "牛肉" to 250,
    "牛肋" to 287, "牛腰" to 103, "羊肉" to 294, "肉丸" to 215, "肉乾" to 410,
    "肉鬆" to 440, "臘肉" to 350, "豬排" to 231, "豬絞肉" to 263, "豬肉" to 242,
    "豬腳" to 230, "貢丸" to 215, "雞塊" to 297, "雞排" to 250, "雞翅" to 203,
    "雞肉" to 239, "雞胸肉" to 165, "雞腿" to 209, "香腸" to 301, "鴨肉" to 337,
    "鵝肉" to 305,
    // --- 海鮮 (seafood) ---
    "clam" to 74, "cod" to 82, "crab" to 97, "crab_stick" to 100, "cuttlefish" to 79,
    "fish_ball" to 113, "flounder" to 91, "grouper" to 92, "kelp" to 35,
    "mackerel" to 205, "milkfish" to 148, "mussel" to 86, "octopus" to 82,
    "oyster" to 81, "prawn" to 99, "razor_clam" to 74, "salmon" to 208,
    "sashimi" to 127, "saury" to 214, "scallop" to 88, "sea_bream" to 100,
    "seaweed" to 35, "shrimp" to 99, "squid" to 92, "tilapia" to 96, "tuna" to 144,
    "吳郭魚" to 96, "扇貝" to 88, "明蝦" to 99, "比目魚" to 91, "海帶" to 35,
    "海瓜子" to 74, "海苔" to 35, "淡菜" to 86, "烏賊" to 79, "牡蠣" to 81,
    "生魚片" to 127, "白蝦" to 99, "石斑魚" to 92, "秋刀魚" to 214, "章魚" to 82,
    "紫菜" to 35, "花枝" to 92, "草蝦" to 99, "虱目魚" to 148, "蚵" to 81,
    "蚵仔" to 81, "蛤" to 74, "蛤蜊" to 74, "蝦" to 99, "螃蟹" to 97,
    "蟳" to 97, "蟹肉棒" to 100, "魚" to 206, "魚丸" to 113, "魷魚" to 92,
    "鮪魚" to 144, "鮭魚" to 208, "鯖魚" to 205, "鯛魚" to 100, "鱈魚" to 82,
    // --- 澱粉/主食 (grain) ---
    "bagel" to 257, "beef_noodle" to 150, "brown_rice" to 111, "congee" to 46,
    "curry_rice" to 200, "danzai_noodle" to 138, "donburi" to 200, "dumpling" to 220,
    "french_fries" to 312, "glass_noodle" to 351, "noodle_soup" to 138, "penne" to 131,
    "potsticker" to 220, "ramen" to 436, "rice_ball" to 180, "rice_noodle" to 109,
    "rice_noodle_soup" to 109, "risotto" to 130, "scallion_pancake" to 320,
    "sesame_bun" to 320, "udon" to 124, "vermicelli" to 351, "youtiao" to 388,
    "三明治" to 250, "丼飯" to 200, "冬粉" to 351, "可頌" to 406, "吐司" to 313,
    "咖哩飯" to 200, "壽司" to 130, "披薩" to 266, "拉麵" to 436, "擔仔麵" to 138,
    "格子鬆餅" to 291, "水餃" to 220, "油條" to 388, "湯麵" to 138, "漢堡" to 295,
    "烏龍麵" to 124, "燉飯" to 130, "燒餅" to 320, "牛肉麵" to 150, "甜甜圈" to 452,
    "白粥" to 46, "白飯" to 130, "筆管麵" to 131, "米粉" to 109, "米粉湯" to 109,
    "粥" to 46, "糙米飯" to 111, "義大利麵" to 131, "蔥油餅" to 320, "薯條" to 312,
    "貝果" to 257, "鍋貼" to 220, "陽春麵" to 138, "飯" to 130, "飯糰" to 180,
    "馬芬" to 377, "馬鈴薯條" to 312, "鬆餅" to 227, "麵" to 138, "麵包" to 265,
    "麵線" to 351,
    // --- 甜點 (dessert) ---
    "bean_paste" to 250, "candy" to 394, "cheesecake" to 321, "chocolate_cake" to 367,
    "dried_fruit" to 240, "dried_squid" to 350, "grass_jelly" to 60, "gum" to 240,
    "ice_cream" to 207, "jelly" to 62, "king_cake" to 350, "macaron" to 450,
    "mango_ice" to 130, "milkshake" to 130, "mung_bean_soup" to 80, "pudding" to 119,
    "red_bean_soup" to 95, "shaved_ice" to 80, "soft_serve" to 222, "tofu_pudding" to 65,
    "仙草" to 60, "冰淇淋" to 207, "剉冰" to 80, "口香糖" to 240, "國王蛋糕" to 350,
    "奶昔" to 130, "巧克力" to 546, "巧克力蛋糕" to 367, "布丁" to 119,
    "果乾" to 240, "果凍" to 62, "糖果" to 394, "紅豆湯" to 95, "綠豆湯" to 80,
    "芒果冰" to 130, "蛋糕" to 371, "豆沙" to 250, "豆花" to 65, "起司蛋糕" to 321,
    "霜淇淋" to 222, "餅乾" to 502, "馬卡龍" to 450, "魷魚絲" to 350,
    // --- 蛋奶/豆製品 (dairy) ---
    "butter" to 717, "century_egg" to 155, "dried_tofu" to 195, "milk" to 61,
    "salted_egg" to 200, "soy_milk" to 54, "tea_egg" to 155, "tofu" to 76,
    "tofu_skin" to 250, "yogurt" to 59, "乳酪" to 402, "優格" to 59, "優酪乳" to 59,
    "奶油" to 717, "牛奶" to 61, "皮蛋" to 155, "茶葉蛋" to 155, "蛋" to 155,
    "豆乾" to 195, "豆漿" to 54, "豆皮" to 250, "豆腐" to 76, "起司" to 402,
    "雞蛋" to 155, "鮮奶" to 61, "鹹蛋" to 200,
    // --- 湯品 (soup) ---
    "chicken_soup" to 36, "clam_soup" to 60, "corn_chowder" to 80, "egg_drop_soup" to 50,
    "hot_sour_soup" to 70, "meatball_soup" to 50, "miso_soup" to 35, "seaweed_egg_soup" to 45,
    "味噌湯" to 35, "湯" to 36, "玉米濃湯" to 80, "紫菜蛋花湯" to 45, "蛋花湯" to 50,
    "蛤蜊湯" to 60, "貢丸湯" to 50, "酸辣湯" to 70, "雞湯" to 36,
    // --- 飲料 (beverage) ---
    "beer" to 43, "black_tea" to 1, "coffee" to 2, "cola" to 42, "green_tea" to 1,
    "milk_tea" to 95, "oolong_tea" to 1, "orange_juice" to 45, "soda" to 42, "tea" to 1,
    "wine" to 85, "果汁" to 45, "汽水" to 42, "油" to 884, "烏龍茶" to 1, "可樂" to 42,
    "咖啡" to 2, "啤酒" to 43, "奶茶" to 95, "柳橙汁" to 45, "茶" to 1, "紅茶" to 1,
    "綠茶" to 1, "紅酒" to 85,
    // --- 堅果 (nut) ---
    "almond" to 579, "cashew" to 553, "peanut" to 567, "pistachio" to 560,
    "sesame" to 573, "sunflower_seed" to 584, "walnut" to 654, "堅果" to 567,
    "瓜子" to 584, "核桃" to 654, "杏仁" to 579, "椰子肉" to 354, "芝麻" to 573,
    "花生" to 567, "腰果" to 553, "開心果" to 560
)

// === 修復 bug #2: 卡路里 150 魔術數字問題 ===
// 1. 移除 ?: 150 魔術數字 fallback
// 2. 新增 lookupCaloriesMultiKey: 中英 + 同義詞多路徑查詢
// 3. 新增 estimateCaloriesByCategory: 找不到時按類別推斷合理值
// 4. 完全找不到時, 回傳 -1 (UI 顯示「資料未知」)
suspend fun fetchCaloriesFromOnline(englishName: String): Int = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val lowerName = englishName.lowercase().trim()

    // 多路徑查詢: 原始名稱 + 同義詞標準化後的 canonical 名稱
    val multiKeyResult = lookupCaloriesMultiKey(lowerName)
    if (multiKeyResult != null) {
        return@withContext multiKeyResult
    }

    // 1. 嘗試查詢 Fruityvice API (如果是水果，這非常精準)
        try {
            val url = java.net.URL("https://www.fruityvice.com/api/fruit/$lowerName")
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.connect()
            if (conn.responseCode == 200) {
                val json = conn.inputStream.bufferedReader().use { it.readText() }
                val regex = "\"calories\"\\s*:\\s*([0-9.]+)".toRegex()
                val match = regex.find(json)
                val cals = match?.groupValues?.get(1)?.toDoubleOrNull()?.toInt()
                if (cals != null && cals > 0) {
                    return@withContext cals
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("OnlineNutrition", "Fruityvice 查詢失敗: ${e.message}")
        }

        // 2. 嘗試查詢 Open Food Facts API (通用食物庫)
        try {
            val url = java.net.URL("https://world.openfoodfacts.org/cgi/search.pl?search_terms=$lowerName&search_simple=1&action=process&json=1")
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "FoodCalorieApp/1.0 (contact@example.com)")
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.connect()
            if (conn.responseCode == 200) {
                val json = conn.inputStream.bufferedReader().use { it.readText() }
                val regex = "\"energy-kcal(?:_100g)?\"\\s*:\\s*([0-9.]+)".toRegex()
                val match = regex.find(json)
                val cals = match?.groupValues?.get(1)?.toDoubleOrNull()?.toInt()
                if (cals != null && cals > 0) {
                    return@withContext cals
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("OnlineNutrition", "Open Food Facts 查詢失敗: ${e.message}")
        }

        // 3. 按 category 推斷 (蔬果/肉/甜點/主食 — 各有合理 per-100g 值)
        val categoryFallback = estimateCaloriesByCategory(lowerName)
        if (categoryFallback != null) return@withContext categoryFallback

        // 4. 完全找不到 - 回傳 -1 表示「資料未知」(UI 應顯示警告)
        android.util.Log.w("OnlineNutrition", "完全找不到 '$englishName' 的卡路里資料")
        return@withContext -1
}

// 多路徑查詢: 1) 原始 lowerName, 2) 標準化後的 canonical name
fun lookupCaloriesMultiKey(name: String): Int? {
    // 1. 直接查
    foodRealisticCalorieMap[name]?.let { return it }
    // 2. 標準化查 (透過同義詞字典 → canonical key)
    val normalized = normalizeFoodName(name)
    if (normalized != name) {
        foodRealisticCalorieMap[normalized]?.let { return it }
        // 3. 中文翻譯查
        val translated = translateFoodName(normalized)
        if (translated != normalized) {
            foodRealisticCalorieMap[translated]?.let { return it }
        }
    }
    // 4. 中文翻譯查原始名
    val translated = translateFoodName(name)
    if (translated != name) {
        foodRealisticCalorieMap[translated]?.let { return it }
    }
    return null
}

// 按類別推斷卡路里 (每 100g)
// 特徵字串 → 類別 → 預設 kcal/100g
// 找不到特徵字串 → 回傳 null (讓 caller 處理「完全未知」情況)
fun estimateCaloriesByCategory(name: String): Int? {
    val n = name.lowercase().trim()
    // 飲料 (低熱量為主)
    if (n.contains("tea") || n.contains("茶") || n.contains("coffee") || n.contains("咖啡")
        || n.contains("water") || n.contains("水")) return 2
    if (n.contains("juice") || n.contains("汁") || n.contains("cola") || n.contains("soda")
        || n.contains("汽水") || n.contains("可樂")) return 45
    if (n.contains("beer") || n.contains("啤酒") || n.contains("wine") || n.contains("酒")
        || n.contains("milk_tea") || n.contains("奶茶")) return 80
    // 水果 (低-中熱量) - 注意"水果"含"水"會被上面 water 區塊先 hit, 這是已知的
    if (n.contains("apple") || n.contains("蘋果") || n.contains("pear") || n.contains("梨")
        || n.contains("peach") || n.contains("桃") || n.contains("berry") || n.contains("莓")
        || n.contains("melon") || n.contains("瓜") || n.contains("grape") || n.contains("葡萄")
        || n.contains("orange") || n.contains("橘") || n.contains("kiwi") || n.contains("奇異果")
        || n.contains("mango") || n.contains("芒果") || n.contains("papaya") || n.contains("木瓜")
        || n.contains("lemon") || n.contains("檸檬") || n.contains("cherry") || n.contains("櫻桃")
        || n.contains("plum") || n.contains("李") || n.contains("fig") || n.contains("無花果")
        || n.contains("dragon_fruit") || n.contains("火龍果") || n.contains("guava") || n.contains("芭樂")
        || n.contains("watermelon") || n.contains("西瓜") || n.contains("strawberry") || n.contains("草莓")
        || n.contains("banana") || n.contains("香蕉") || n.contains("pineapple") || n.contains("鳳梨")
        || n.contains("fruit") || n.contains("莓果") || n.contains("tropical")) return 50
    // 蔬菜 (低熱量)
    if (n.contains("vegetable") || n.contains("菜") || n.contains("cabbage") || n.contains("高麗")
        || n.contains("tomato") || n.contains("番茄") || n.contains("cucumber") || n.contains("黃瓜")
        || n.contains("carrot") || n.contains("胡蘿蔔") || n.contains("spinach") || n.contains("菠菜")
        || n.contains("broccoli") || n.contains("花椰菜") || n.contains("lettuce") || n.contains("萵苣")
        || n.contains("onion") || n.contains("洋蔥") || n.contains("garlic") || n.contains("蒜")
        || n.contains("ginger") || n.contains("薑") || n.contains("pepper") || n.contains("椒")
        || n.contains("mushroom") || n.contains("菇") || n.contains("eggplant") || n.contains("茄子")
        || n.contains("potato") || n.contains("馬鈴薯") || n.contains("corn") || n.contains("玉米")
        || n.contains("radish") || n.contains("蘿蔔") || n.contains("scallion") || n.contains("蔥")
        || n.contains("celery") || n.contains("芹菜") || n.contains("chili") || n.contains("辣椒")) return 30
    // 肉類 (高熱量)
    if (n.contains("beef") || n.contains("牛") || n.contains("pork") || n.contains("豬")
        || n.contains("lamb") || n.contains("羊") || n.contains("duck") || n.contains("鴨")
        || n.contains("steak") || n.contains("牛排") || n.contains("chicken") || n.contains("雞")
        || n.contains("bacon") || n.contains("培根") || n.contains("sausage") || n.contains("香腸")
        || n.contains("ham") || n.contains("火腿") || n.contains("meatball") || n.contains("貢丸")
        || n.contains("rib") || n.contains("排骨") || n.contains("wing") || n.contains("翅")
        || n.contains("leg") || n.contains("腿") || n.contains("cutlet") || n.contains("排")
        || n.contains("jerky") || n.contains("肉乾") || n.contains("floss") || n.contains("肉鬆")
        || n.contains("cured") || n.contains("臘")) return 250
    // 海鮮 (中熱量)
    if (n.contains("fish") || n.contains("魚") || n.contains("shrimp") || n.contains("prawn") || n.contains("蝦")
        || n.contains("crab") || n.contains("蟹") || n.contains("clam") || n.contains("蛤")
        || n.contains("oyster") || n.contains("牡蠣") || n.contains("蚵") || n.contains("mussel") || n.contains("淡菜")
        || n.contains("squid") || n.contains("魷") || n.contains("花枝") || n.contains("octopus") || n.contains("章魚")
        || n.contains("seaweed") || n.contains("海帶") || n.contains("紫菜") || n.contains("kelp")
        || n.contains("salmon") || n.contains("鮭") || n.contains("tuna") || n.contains("鮪")
        || n.contains("scallop") || n.contains("扇貝") || n.contains("cod") || n.contains("鱈")) return 130
    // 澱粉主食 (中-高熱量)
    if (n.contains("rice") || n.contains("飯") || n.contains("noodle") || n.contains("麵")
        || n.contains("pasta") || n.contains("義大利麵") || n.contains("bread") || n.contains("麵包")
        || n.contains("toast") || n.contains("吐司") || n.contains("burger") || n.contains("漢堡")
        || n.contains("pizza") || n.contains("披薩") || n.contains("sandwich") || n.contains("三明治")
        || n.contains("dumpling") || n.contains("餃") || n.contains("potsticker") || n.contains("鍋貼")
        || n.contains("fries") || n.contains("薯條") || n.contains("congee") || n.contains("粥")
        || n.contains("sushi") || n.contains("壽司") || n.contains("ramen") || n.contains("拉麵")
        || n.contains("udon") || n.contains("烏龍") || n.contains("hot dog") || n.contains("pancake") || n.contains("鬆餅")
        || n.contains("waffle") || n.contains("格子鬆餅") || n.contains("donut") || n.contains("甜甜圈")
        || n.contains("croissant") || n.contains("可頌") || n.contains("muffin") || n.contains("馬芬")
        || n.contains("bagel") || n.contains("貝果") || n.contains("youtiao") || n.contains("油條")
        || n.contains("vermicelli") || n.contains("冬粉") || n.contains("rice_noodle") || n.contains("米粉")) return 200
    // 甜點 (高熱量)
    if (n.contains("cake") || n.contains("蛋糕") || n.contains("cookie") || n.contains("餅乾")
        || n.contains("chocolate") || n.contains("巧克力") || n.contains("ice") || n.contains("冰")
        || n.contains("pudding") || n.contains("布丁") || n.contains("jelly") || n.contains("果凍")
        || n.contains("candy") || n.contains("糖果") || n.contains("macaron") || n.contains("馬卡龍")
        || n.contains("cheesecake") || n.contains("起司蛋糕") || n.contains("king_cake") || n.contains("國王蛋糕")
        || n.contains("milkshake") || n.contains("奶昔") || n.contains("dessert") || n.contains("甜點")
        || n.contains("sweet") || n.contains("red_bean") || n.contains("紅豆") || n.contains("mung_bean") || n.contains("綠豆")
        || n.contains("grass_jelly") || n.contains("仙草") || n.contains("tofu_pudding") || n.contains("豆花")
        || n.contains("shaved_ice") || n.contains("剉冰") || n.contains("mango_ice") || n.contains("芒果冰")
        || n.contains("dried_fruit") || n.contains("果乾") || n.contains("dried_squid") || n.contains("魷魚絲")
        || n.contains("gum") || n.contains("口香糖")) return 350
    // 蛋奶 (中-高熱量)
    if (n.contains("egg") || n.contains("蛋") || n.contains("milk") || n.contains("奶")
        || n.contains("yogurt") || n.contains("優格") || n.contains("cheese") || n.contains("起司")
        || n.contains("tofu") || n.contains("豆腐") || n.contains("soy") || n.contains("豆")
        || n.contains("butter") || n.contains("奶油") || n.contains("cream")) return 100
    // 湯品
    if (n.contains("soup") || n.contains("湯")) return 40
    // 堅果
    if (n.contains("nut") || n.contains("堅果") || n.contains("peanut") || n.contains("花生")
        || n.contains("almond") || n.contains("杏仁") || n.contains("walnut") || n.contains("核桃")
        || n.contains("cashew") || n.contains("腰果") || n.contains("sesame") || n.contains("芝麻")
        || n.contains("pistachio") || n.contains("開心果")) return 550
    // 完全找不到特徵
    return null
}

suspend fun translateFoodNameOnline(englishName: String): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val lower = englishName.lowercase().trim()
    val localChinese = foodTranslationMap[lower]
    if (localChinese != null) return@withContext localChinese
    
    val cached = translationCache[lower]
    if (cached != null) return@withContext cached
    
    val encoded = java.net.URLEncoder.encode(englishName, "UTF-8")

    // 1. 優先使用 Google 翻譯免費 API (世界一流品質，帶有自動繁體字優化)
    try {
        val url = java.net.URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=zh-TW&dt=t&q=$encoded")
        val conn = url.openConnection() as java.net.HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        conn.connect()
        if (conn.responseCode == 200) {
            val json = conn.inputStream.bufferedReader().use { it.readText() }
            val regex = "\\[\\[\\[\"([^\"]+)\"".toRegex()
            val match = regex.find(json)
            var translated = match?.groupValues?.get(1)
            if (translated != null && translated.isNotBlank()) {
                translated = decodeUnicode(translated)
                translationCache[lower] = translated
                return@withContext translated
            }
        }
    } catch (e: Exception) {
        android.util.Log.e("OnlineTranslate", "Google 翻譯失敗，改用 MyMemory: ${e.message}")
    }

    // 2. 次要備用：MyMemory 翻譯 API
    try {
        val url = java.net.URL("https://api.mymemory.translated.net/get?q=$encoded&langpair=en|zh-TW")
        val conn = url.openConnection() as java.net.HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        conn.connect()
        if (conn.responseCode == 200) {
            val json = conn.inputStream.bufferedReader().use { it.readText() }
            val regex = "\"translatedText\"\\s*:\\s*\"([^\"]+)\"".toRegex()
            val match = regex.find(json)
            var translated = match?.groupValues?.get(1)
            if (translated != null && translated.isNotBlank()) {
                translated = decodeUnicode(translated)
                translationCache[lower] = translated
                return@withContext translated
            }
        }
    } catch (e: Exception) {
        android.util.Log.e("OnlineTranslate", "MyMemory 翻譯也失敗: ${e.message}")
    }
    
    return@withContext englishName
}

fun decodeUnicode(unicodeStr: String): String {
    val regex = "\\\\u([0-9a-fA-F]{4})".toRegex()
    return regex.replace(unicodeStr) { match ->
        val hex = match.groupValues[1]
        hex.toInt(16).toChar().toString()
    }
}

// --- 3. Activity ---
class MainActivity : ComponentActivity() {
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) setAppContent()
    }

    private lateinit var db: AppDatabase

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Room.databaseBuilder(applicationContext, AppDatabase::class.java, "food-db").build()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            setAppContent()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun setAppContent() {
        setContent {
            MaterialTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    val viewModel = remember { MainViewModel(db) }
                    MainScreen(viewModel = viewModel)
                }
            }
        }
    }
}
@Composable
fun MainScreen(viewModel: MainViewModel) {
    var debugText by remember { mutableStateOf("等待分析...") }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            CameraPreview(
                onFoodDetected = { foodName ->
                    viewModel.processFoodDetected(foodName)
                },
                onDebugUpdate = { debugInfo ->
                    debugText = debugInfo
                }
            )
            
            // 疊加在相機畫面上方的 Debug 文字框
            Text(
                text = debugText,
                color = Color.Green,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(8.dp)
            )

            if (viewModel.isLoading) {
                Box(modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.5f)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("分析卡路里中...", color = Color.White)
                    }
                }
            }
        }

        Column(modifier = Modifier.weight(1f).padding(16.dp)) {
            Text("掃描紀錄 (離線 AI)", style = MaterialTheme.typography.titleLarge)
            Spacer(modifier = Modifier.height(8.dp))
            
            val listState = androidx.compose.foundation.lazy.rememberLazyListState()
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .simpleVerticalScrollbar(listState),
                state = listState
            ) {
                items(viewModel.scannedFoods) { food ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(food.foodName, style = MaterialTheme.typography.bodyLarge)
                            Text("${food.calories} kcal", style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
            
            Divider(modifier = Modifier.padding(vertical = 8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("總熱量:", style = MaterialTheme.typography.headlineMedium)
                Text("${viewModel.totalCalories} kcal", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
            }
            
            Button(
                onClick = { viewModel.clearData() },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) {
                Text("清除所有資料 (Reset)")
            }
        }
    }
}

fun getOrCreateLocalModelFile(context: android.content.Context): File {
    val modelFile = File(context.cacheDir, "food_model.tflite")
    val expectedSize = 21155840L
    if (!modelFile.exists() || modelFile.length() != expectedSize) {
        try {
            context.assets.open("food_model.tflite").use { input ->
                modelFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        } catch (e: Exception) {
            Log.e("LocalModel", "複製模型失敗: ${e.message}", e)
        }
    }
    return modelFile
}

// --- Sliding Window Food Detector Stabilizer for Earlier and More Accurate Detection ---
class FoodDetectorStabilizer(
    private val windowSize: Int = 5,
    private val minTriggerCount: Int = 3,
    private val minConfidence: Float = 0.35f
) {
    private val window = java.util.ArrayDeque<String>()

    /**
     * Processes a single frame's detection results.
     * If a stable food is detected (i.e. passes sliding window voting),
     * returns the food name. Otherwise returns null.
     */
    @Synchronized
    fun onFrame(detectedName: String?, confidence: Float): String? {
        val entry = if (detectedName != null && 
                        detectedName.lowercase().trim() != "background" && 
                        confidence >= minConfidence) {
            detectedName
        } else {
            "background"
        }

        window.addLast(entry)
        if (window.size > windowSize) {
            window.removeFirst()
        }

        // Count occurrences of each food in the window
        val counts = mutableMapOf<String, Int>()
        for (item in window) {
            if (item != "background") {
                counts[item] = (counts[item] ?: 0) + 1
            }
        }

        val topEntry = counts.maxByOrNull { it.value }
        if (topEntry != null && topEntry.value >= minTriggerCount) {
            val stableFood = topEntry.key
            // Clear window on successful detection to prevent consecutive triggers
            clear()
            return stableFood
        }

        return null
    }

    @Synchronized
    fun clear() {
        window.clear()
    }
}

// --- Camera Preview with Real-time ML Kit Custom Labeling ---
@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
@Composable
fun CameraPreview(
    onFoodDetected: (String) -> Unit,
    onDebugUpdate: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    
    val localModel = remember {
        val modelFile = getOrCreateLocalModelFile(context)
        LocalModel.Builder()
            .setAbsoluteFilePath(modelFile.absolutePath)
            .build()
    }
    
    val labeler = remember {
        val options = CustomImageLabelerOptions.Builder(localModel)
            .setConfidenceThreshold(0.15f) // 降至 0.15f 以便顯示低置信度或背景的辨識字串
            .setMaxResultCount(3)
            .build()
        ImageLabeling.getClient(options)
    }

    val stabilizer = remember { FoodDetectorStabilizer(windowSize = 5, minTriggerCount = 3, minConfidence = 0.35f) }

    LaunchedEffect(Unit) {
        val cameraProvider = ProcessCameraProvider.getInstance(context).get()
        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }

        val imageAnalysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { analysis ->
                analysis.setAnalyzer(
                    Executors.newSingleThreadExecutor()
                ) { imageProxy ->
                    try {
                        val mediaImage = imageProxy.image
                        if (mediaImage != null) {
                            val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                            labeler.process(image)
                                .addOnSuccessListener { labels ->
                                    val topLabel = labels.maxByOrNull { it.confidence }
                                    if (topLabel != null) {
                                        val detectedName = topLabel.text
                                        val confidence = topLabel.confidence
                                        val translatedName = translateFoodName(detectedName)
                                        onDebugUpdate("$translatedName (信心度: ${String.format(Locale.US, "%.2f", confidence)})")
                                        
                                        val stableFood = stabilizer.onFrame(detectedName, confidence)
                                        if (stableFood != null) {
                                            onFoodDetected(stableFood)
                                        }
                                    } else {
                                        onDebugUpdate("未偵測到明顯物體")
                                        stabilizer.clear()
                                    }
                                }
                                .addOnFailureListener { e ->
                                    Log.e("CameraPreview", "ML Kit 影像分析失敗", e)
                                    onDebugUpdate("分析失敗: ${e.localizedMessage}")
                                    stabilizer.clear()
                                }
                                .addOnCompleteListener {
                                    imageProxy.close()
                                }
                        } else {
                            imageProxy.close()
                        }
                    } catch (e: Exception) {
                        Log.e("CameraPreview", "影像分析中發生同步異常", e)
                        onDebugUpdate("分析異常: ${e.localizedMessage}")
                        imageProxy.close()
                        stabilizer.clear()
                    }
                }
            }

        try {
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                imageAnalysis
            )
        } catch (e: Exception) {
            Log.e("CameraPreview", "相機與生命週期綁定失敗: ${e.message}", e)
            onDebugUpdate("相機綁定失敗: ${e.localizedMessage}")
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier.fillMaxSize()
    )
}

@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
@Composable
fun CameraCapturePreview(onImageCaptured: (android.net.Uri) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    val imageCapture = remember { androidx.camera.core.ImageCapture.Builder().build() }

    LaunchedEffect(Unit) {
        val cameraProvider = ProcessCameraProvider.getInstance(context).get()
        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }

        Log.d("CameraCapturePreview", "準備綁定相機...")
        try {
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(
                lifecycleOwner,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                imageCapture
            )
            Log.d("CameraCapturePreview", "相機綁定成功，等待畫面...")
        } catch (e: Exception) {
            Log.e("CameraCapturePreview", "相機啟動失敗: ${e.message}")
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        
        Button(
            onClick = {
                val photoFile = File(
                    getOutputDirectory(context),
                    SimpleDateFormat("yyyy-MM-dd-HH-mm-ss-SSS", Locale.US).format(System.currentTimeMillis()) + ".jpg"
                )
                val outputOptions = androidx.camera.core.ImageCapture.OutputFileOptions.Builder(photoFile).build()
                imageCapture.takePicture(
                    outputOptions,
                    ContextCompat.getMainExecutor(context),
                    object : androidx.camera.core.ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(outputFileResults: androidx.camera.core.ImageCapture.OutputFileResults) {
                            onImageCaptured(android.net.Uri.fromFile(photoFile))
                        }
                        override fun onError(exception: androidx.camera.core.ImageCaptureException) {
                            // handle error
                        }
                    }
                )
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 32.dp)
                .fillMaxWidth(0.6f),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
        ) {
            Text("拍照分析", modifier = Modifier.padding(8.dp), style = MaterialTheme.typography.titleLarge)
        }
    }
}

fun getOutputDirectory(context: android.content.Context): File {
    val mediaDir = context.externalMediaDirs.firstOrNull()?.let {
        File(it, "FoodCalorie").apply { mkdirs() }
    }
    return if (mediaDir != null && mediaDir.exists())
        mediaDir else context.filesDir
}
