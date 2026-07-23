# AI Food Calorie Tracker

Android App — 拍照就能知道食物熱量（離線即可）。

## 功能

- 📷 **AI 影像辨識**：TensorFlow Lite 自訂模型，44 種食物即時偵測
- 🔍 **智慧搜尋**：Levenshtein 模糊比對 + 同義詞正規化（青蘋果→蘋果）
- 🌐 **中英雙語**：500+ 食物資料庫（USDA + TFDA 公開資料）
- 💾 **離線優先**：ML Kit + Room 本地資料庫，無網路也能用
- 📊 **熱量累計**：自動加總每餐熱量

## 技術架構

| 層 | 技術 |
|---|---|
| UI | Jetpack Compose + Material3 |
| 模型 | TensorFlow Lite (Custom Image Labeler, ML Kit) |
| 相機 | CameraX |
| 資料庫 | Room |
| 語言 | Kotlin |

## 建置

```bash
./gradlew assembleDebug    # Debug APK
./gradlew assembleRelease # Release APK (需 signing key)
```

> Debug APK 安裝到 Telegram 可傳送（~30MB，arm64 only）

## 支援食物

水果、蔬菜、肉類、海鮮、澱粉、甜點、蛋奶、湯品、飲料、堅果 — 共 500+ 種（附熱量 per 100g）
