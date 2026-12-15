# WatchLineFix

專為 **Samsung 手機搭配 Galaxy Watch（Wear OS）** 解決 LINE 語音／視訊來電顯示 **「未知（Unknown）」** 問題所設計的 **100% 離線單一整合安裝包**（手機端 APK 內嵌同簽章手錶端 APK）。

> 📥 **直接下載正式版 APK**：前往 [Releases 最新版本](https://github.com/sanchao6682/WatchLineFix/releases/latest) 下載 **`WatchLineFix-v1.0.1-AllInOne.apk`**（僅 2.90 MB）

## 核心特色

* **100% 離線、零網路權限**：手機端與手錶端 `AndroidManifest.xml` 均**完全不宣告 `INTERNET` 權限**，所有聯絡人姓名與頭像僅透過本機藍牙 Wear Data Layer 同步。
* **原廠風格手錶全螢幕來電介面**：
  * 顯示 **LINE 聯絡人姓名 + LINE 圓形大頭貼**。
  * **左邊綠色「接聽」＋右邊紅色「拒接」**一鍵直覺操作。
  * 直接透過手錶本機藍牙 HFP（`TelecomManager`）接聽與掛斷，**聲音與麥克風 100% 原生走 Galaxy Watch**。
* **手機與手錶皆支援音訊位置切換**：
  * **手機端總覽頁**：提供「通話音訊位置」卡片，可即時查看目前音訊裝置與外接藍牙耳機（Galaxy Buds / AirPods），切換聽筒／擴音／耳機，或一鍵開啟 LINE 通話音訊選單。
  * **手錶端通話中**：單獨戴手錶顯示「切回手機 / 掛斷」；連有藍牙耳機時自動顯示「切手機 / 切耳機 / 掛斷」。
* **掛斷即時同步 & 隨時返回**：
  * 雙重偵測（手機端 + 手錶本機 HFP 狀態），手機或對方掛斷後手錶於 1 秒內自動退回錶面。
  * 通話中若滑開畫面，可透過手錶通知列「返回 WatchLineFix」按鈕或點擊手錶 App 圖示隨時跳回。
* **單一 APK 內嵌手錶版**：
  * 手機端內嵌同憑證簽署的手錶 APK，點「安裝手錶端 APK」即可自動匯出至手機「下載」資料夾並一鍵呼叫 **Wear Installer 2 / GeminiMan / Bugjaeger** 推送到手錶，免電腦即可完成雙端安裝。

## 自行建置單一整合正式版 APK

1. 準備一份共用的簽章金鑰並設定於根目錄 `keystore.properties`（手機端 `:app` 與手錶端 `:wear` **必須使用同一把金鑰與相同的 `applicationId = com.watchlinefix`**，Wear OS 藍牙 Data Layer 才允許互通）：
   ```properties
   storeFile=keystore/watchlinefix-release.jks
   storePassword=<password>
   keyAlias=watchlinefix
   keyPassword=<password>
   ```
2. 建置手錶端正式版並內嵌至手機端 `assets/`，再執行單元測試與建置單一整合版正式 APK：
   ```bash
   ./gradlew :wear:assembleRelease
   mkdir -p app/src/main/assets
   cp wear/build/outputs/apk/release/wear-release.apk app/src/main/assets/WatchLineFix-Watch.apk
   ./gradlew :app:testReleaseUnitTest :app:assembleRelease
   ```
3. 產出位置：`app/build/outputs/apk/release/app-release.apk`
