# WatchLineFix

專為 **Samsung 手機搭配 Galaxy Watch（Wear OS）** 解決 LINE 語音／視訊來電顯示 **「未知（Unknown）」** 問題所設計的 **100% 離線雙端套件**（手機端 + 手錶端）。

> 完整安裝與分享說明請參閱：[release/安裝與使用說明.md](release/安裝與使用說明.md)

## 核心特色

* **100% 離線、零網路權限**：手機端與手錶端 `AndroidManifest.xml` 均**完全不宣告 `INTERNET` 權限**，所有聯絡人姓名與頭像僅透過本機藍牙 Wear Data Layer 同步。
* **原廠風格手錶全螢幕來電介面**：
  * 顯示 **LINE 聯絡人姓名 + LINE 圓形大頭貼**。
  * **左邊綠色「接聽」＋右邊紅色「拒接」**一鍵直覺操作。
  * 直接透過手錶本機藍牙 HFP（`TelecomManager`）接聽與掛斷，**聲音與麥克風 100% 原生走 Galaxy Watch**。
* **通話中音訊一鍵切換**：
  * 單獨戴手錶時：左邊藍色 **「切回手機」**、右邊紅色 **「掛斷」**。
  * 手機連接藍牙耳機（如 Galaxy Buds / AirPods）時：自動偵測並切換為 **「切手機 / 切耳機 / 掛斷」** 三鍵介面。
* **掛斷即時同步 & 隨時返回**：
  * 雙重偵測（手機端 + 手錶本機 HFP 狀態），手機或對方掛斷後手錶於 1 秒內自動退回錶面。
  * 通話中若滑開畫面，可透過手錶通知列「返回 WatchLineFix」按鈕或點擊手錶 App 圖示隨時跳回。
* **極致省電與低延遲**：
  * 預設不攔截一般行動電話（保持 Galaxy Wearable 原廠「電話」開啟），零額外耗電。
  * 啟動預熱手錶節點快取、來電零阻塞直推、背景非同步壓縮 96×96 頭像，並以 R8 正式版精簡壓縮。

## 建置正式版 APK

1. 準備一份共用的簽章金鑰並設定於根目錄 `keystore.properties`（手機端 `:app` 與手錶端 `:wear` **必須使用同一把金鑰與相同的 `applicationId = com.watchlinefix`**，Wear OS 藍牙 Data Layer 才允許互通）：
   ```properties
   storeFile=keystore/watchlinefix-release.jks
   storePassword=<password>
   keyAlias=watchlinefix
   keyPassword=<password>
   ```
2. 執行單元測試與建置單一整合版 APK（內嵌手錶 APK＋一鍵呼叫安裝工具）或 Google Play AAB：
   ```bash
   # 先建置手錶端正式版並內嵌至手機端 assets/
   ./gradlew :wear:assembleRelease
   cp wear/build/outputs/apk/release/wear-release.apk app/src/main/assets/WatchLineFix-Watch.apk

   # 建置單一整合版正式 APK（含手機＋內嵌手錶版，維持零 INTERNET 權限）
   ./gradlew :app:testReleaseUnitTest :app:assembleRelease

   # 或建置 Google Play 上架用雙端 AAB（手機 versionCode=1xxxx、手錶 versionCode=2xxxx）
   ./gradlew :app:testReleaseUnitTest :app:bundleRelease :wear:bundleRelease
   ```
3. 產出位置：
   * 單一整合版 APK：`release/WatchLineFix-v1.0.1-AllInOne.apk`（內嵌 `WatchLineFix-Watch-v1.0.1.apk`）
   * Google Play AAB：`release/play_store/`（詳見 [release/play_store/GooglePlay上架與同步安裝指南.md](release/play_store/GooglePlay上架與同步安裝指南.md)）
