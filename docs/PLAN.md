# Samsung Watch LINE 來電顯示修正工具（手機端 APK）規劃書

本文件針對「Samsung 手機搭配 Galaxy Watch Ultra 2 接收 LINE 語音來電時顯示『未知（Unknown）』」的問題，依據現有 ADB 除錯證據，規劃一款**免 Root、純安裝於手機端**的 Android APK 解決方案。

---

## 1. 先釐清兩個關鍵技術現實（避免踩坑）

在開始設計 APK 之前，有兩個 Android 系統底層限制必須先看清楚，這會直接決定 APK 的架構走向：

### ① `dumpsys` 中的 `HfpClientConnectionService` 與 `com.google.wear.services` 位於手錶端
* 除錯紀錄中看到的 `HfpClientConnectionService`（藍牙 HFP Client 角色）與 `com.google.wear.services`（Wear OS 服務）主要是 **Galaxy Watch 端的系統元件**；手機端則是 HFP Audio Gateway（AG）。
* 因此，若空白的 `com.samsung.android.incallui` 通知是產生在**手錶端**，純手機端 App（包含 MacroDroid）無法直接讀取或刪除手錶端的系統通知。

### ② 第三方 App 無法直接刪除系統的 `ONGOING_EVENT` 通話通知
* 即使手機端也有 `com.samsung.android.incallui` 產生 `flags=ONGOING_EVENT`、`category=call` 的通知，Android 的 `NotificationManagerService` 預設禁止一般第三方 `NotificationListenerService` 呼叫 `cancelNotification()` 強制清除不可滑除的系統通話通知。
* 此外，Galaxy Wearable 與本 App 同時監聽通知時會存在毫秒級的競爭條件（Race Condition），往往在清除前就已同步到手錶。

> [!IMPORTANT]
> **關鍵突破點就在您已驗證的 A/B 測試結果：**
> 關閉手機端 Galaxy Wearable 的「電話／通話」通知後，LINE 來電就能 100% 正常顯示聯絡人名稱；而該做法唯一的副作用是「影響一般電信電話的通知行為」。因此，手機端 APK 應該從**「補齊分流與整合」**著手，而非硬去刪除系統通話通知。

---

## 2. 核心架構：雙模式可切換設計（Dual-Mode APK）

建議將 APK 設計成支援兩種工作模式，**以模式 A 作為穩定預設（MVP）**，並內建**模式 B 作為實驗性 Telecom 整合驗證**，讓使用者在實機上可直接切換測試：

| 比較項目 | 模式 A：智慧通話分流橋接器（推薦 MVP） | 模式 B：LINE Telecom 整合代理器（進階實驗） |
| :--- | :--- | :--- |
| **核心思路** | 關閉 Galaxy Wearable 原生「電話」通知，由本 APK 接手轉發**一般電信來電／未接來電**，讓 LINE 走原生推播並可選強化通知 | 由本 APK 實作 `ConnectionService`，攔截 LINE 來電通知後**主動注入 Android Telecom**，幫 LINE 補齊系統通話整合 |
| **解決根因方式** | 繞過空白 `Unknown` 覆蓋路徑，補齊電信通話通知缺口 | 試圖將正確聯絡人名稱送入 Telecom → HFP 管線 |
| **穩定度** | ⭐⭐⭐⭐⭐（100% 建立在已驗證的 A/B 測試上） | ⭐⭐⭐（取決於 One UI Telecom 與 LINE 音訊焦點相容性） |
| **音訊／通話衝突風險** | 極低（完全不介入 Telecom 音訊通道與藍牙 SCO） | 中高（虛擬連線若未即時釋放可能搶走 LINE 麥克風，或與原本的未知 HFP 形成雙重來電） |
| **需要手動搭配設定** | 需於 Galaxy Wearable 關閉「電話」通知、開啟本 APK 通知 | 需於系統「通話帳戶」啟用本 APK（若採 `CALL_PROVIDER`） |
| **免 Root / 公開 API** | 完全標準 API，免 Root | 完全標準 API，免 Root |

---

## 3. 運作流程設計

### 模式 A：智慧通話分流橋接（穩定預設）

```mermaid
flowchart TD
    A["手機端收到來電事件"] --> B{"事件來源判斷"}

    B -->|"jp.naver.line.android 來電通知"| C["LINE 來電路徑"]
    C --> D["Galaxy Wearable 已關閉原生『電話』通知"]
    D --> E["手錶僅接收 LINE 原始通知<br/>（或本 APK 強化版 LINE 通知）"]
    E --> F["Galaxy Watch 正常顯示 LINE 聯絡人姓名"]

    B -->|"真實電信來電<br/>(手機端 incallui / Telephony / CallScreening)"| G["本 APK 擷取真實來電姓名、號碼<br/>與原生接聽／掛斷 PendingIntent"]
    G --> H["本 APK 發送高優先級橋接通知<br/>（含接聽／拒接動作與未接來電補發）"]
    H --> I["Galaxy Wearable 同步本 APK 通知"]
    I --> J["Galaxy Watch 正常顯示一般電話與未接提醒"]
```

#### 模式 A 的精巧實作細節
1. **避免重複通知**：只在偵測到「真實電信來電（有實際來電號碼，或手機端 `incallui` 帶有非空聯絡人資訊）」時才由本 APK 發送橋接通知；遇到 `title=null && text=null` 的空白系統通話事件直接忽略。
2. **安全轉發「接聽／掛斷」按鈕**：優先直接復用手機端原生 `com.samsung.android.incallui` 通知內建的 `Notification.Action`（`PendingIntent`），不需使用 Android 9+ 已棄用的系統掛斷 API；僅在系統未提供 Action 時才退回 `TelecomManager`（`ANSWER_PHONE_CALLS`）。
3. **LINE 通知強化（可選開關）**：部分使用者反映 LINE 原生通知在手錶上只震動一次容易漏接。APK 可選「強化 LINE 來電通知」模式——讀取 LINE 來電通知的聯絡人名稱、頭像與接聽／掛斷 `PendingIntent`，轉發為自訂震動／持續型 Wear 友善通知（開啟此功能時改於 Galaxy Wearable 關閉 LINE 原生通知，避免雙重提醒）。

---

### 模式 B：LINE Telecom 整合代理（實驗功能）

```mermaid
sequenceDiagram
    participant LINE as "LINE App (手機)"
    participant NLS as "本 APK NotificationListener"
    participant CS as "本 APK ConnectionService"
    participant TEL as "Android Telecom / BT HFP"
    participant WATCH as "Galaxy Watch Ultra 2"

    LINE->>NLS: 發布來電通知（含姓名、接聽/掛斷 PendingIntent）
    NLS->>CS: 解析聯絡人姓名並觸發 addNewIncomingCall()
    CS->>TEL: 建立虛擬 Connection（設定 CallerDisplayName）
    TEL->>WATCH: 透過 Telecom/HFP 推送帶正確姓名的來電介面

    alt 使用者在手錶按「接聽」
        WATCH->>TEL: HFP 接聽指令
        TEL->>CS: 觸發 Connection.onAnswer()
        CS->>LINE: 執行 LINE 原生「接聽 PendingIntent」
        CS->>TEL: 立即釋放虛擬 Connection（避免搶佔 LINE 音訊焦點）
    else 使用者在手錶按「掛斷」
        WATCH->>TEL: HFP 掛斷指令
        TEL->>CS: 觸發 Connection.onReject()
        CS->>LINE: 執行 LINE 原生「拒接 PendingIntent」
        CS->>TEL: 結束虛擬 Connection
    end
```

> [!WARNING]
> **模式 B 必須在實機上驗證的三個風險點：**
> 1. **音訊通道衝突**：LINE 接通後使用 `AudioManager.MODE_IN_COMMUNICATION`，若虛擬 Telecom `Connection` 未在 `onAnswer()` 後立即結束，可能導致 LINE 麥克風靜音；但若立即結束，手錶通話畫面會同步退回。
> 2. **雙重來電競爭**：LINE 原本觸發的無名 HFP 訊號與我們注入的 Telecom 來電可能同時存在，需實測 One UI 6/7 會以哪一個為主畫面。
> 3. **通話類型選擇**：`PhoneAccount.CAPABILITY_SELF_MANAGED`（系統自動管理，不需進電話設定啟用，但部分三星版本不會透過 HFP 轉給手錶）vs `PhoneAccount.CAPABILITY_CALL_PROVIDER`（一定走 Telecom/HFP，但需手動於手機「通話帳戶」開啟開關）。

---

## 4. APK 技術架構與模組規劃

建議採用現代輕量 Android 原生技術棧，**無須連網權限、完全離線運作、極低耗電**：

* **語言與框架**：Kotlin + Jetpack Compose（Material 3）+ Coroutines / Flow
* **目標 SDK**：`minSdk = 31`（Android 12+，涵蓋現代 Samsung 旗艦機）、`targetSdk = 35`（Android 15 / One UI 7）
* **背景存活策略**：以 `NotificationListenerService` 由 Android 系統自動綁定常駐，**平時不開前台服務**，零背景輪詢耗電（僅在設定頁引導將本 App 設為三星「未受限制」電池模式，避免被 Deep Sleep 休眠）。

### 模組結構

```text
app/src/main/java/com/watchlinefix/
├── service/
│   ├── CallNotificationListenerService.kt   # 核心監聽器：攔截 LINE 與手機端 incallui 通知
│   ├── CellularCallScreeningService.kt      # 標準來電過濾服務：取得真實電信號碼
│   └── LineTelecomConnectionService.kt      # [模式 B] Android Telecom ConnectionService 實作
├── parser/
│   ├── LineNotificationParser.kt            # 解析 LINE 來電通知（姓名、群組/個人、頭像、接聽/掛斷 Action）
│   └── InCallNotificationParser.kt          # 解析 Samsung InCallUI 通知（過濾空白通知、擷取電信來電資訊）
├── bridge/
│   ├── WatchNotificationBridge.kt           # 發送針對 Wear OS 優化的橋接通知（含未接來電補發）
│   ├── CallStateMachine.kt                  # 狀態機：Idle / LineRinging / CellularRinging / Ended（防重複與漏清除）
│   └── TelecomProxyController.kt            # [模式 B] 管理 PhoneAccount 註冊與 Connection 生命週期
├── diagnostics/
│   ├── CallEventLogger.kt                   # 記錄最近 50 筆來電通知快照（含 extras/actions/timestamp）
│   └── DiagnosticsExporter.kt               # 一鍵複製／匯出純文字除錯報告（可脫敏聯絡人名稱）
└── ui/
    ├── DashboardScreen.kt                   # 主頁：狀態總覽、模式 A/B 切換、權限健康檢查
    ├── SetupWizardScreen.kt                 # 引導頁：一步步帶設定通知存取、Galaxy Wearable 通知開關、電池不受限制
    └── DiagnosticsScreen.kt                 # 除錯頁：即時顯示攔截到的 LINE / InCallUI 通知欄位，方便微調解析規則
```

---

## 5. 權限設計與隱私邊界

* **完全不宣告 `android.permission.INTERNET`**：從系統層保證聯絡人姓名與通話紀錄絕不會離開手機。

| 權限 / 系統角色 | 用途 | 必要程度 |
| :--- | :--- | :--- |
| `BIND_NOTIFICATION_LISTENER_SERVICE`（通知存取權） | 讀取 LINE 來電通知內容與 Action、監聽手機端 `incallui` 狀態 | **核心必要** |
| `POST_NOTIFICATIONS` | 發送橋接後的電信來電／未接來電／強化 LINE 通知至 Galaxy Watch | **核心必要** |
| `READ_CONTACTS` | 依電信來電號碼反查聯絡人姓名與頭像（僅在 `incallui` 未帶名稱時使用） | 建議開啟 |
| `READ_PHONE_STATE` / `ROLE_CALL_SCREENING` | 精準區分真實電信來電狀態（響鈴／接通／掛斷／未接） | 建議開啟（模式 A） |
| `MANAGE_OWN_CALLS` / `BIND_TELECOM_CONNECTION_SERVICE` | 註冊虛擬 Telecom `PhoneAccount` | 僅模式 B 需要 |
| 忽略電池最佳化（Samsung「未受限制」） | 防止 One UI 在待機時休眠 `NotificationListenerService` | 強烈建議 |

---

## 6. 開發前建議先確認的 2 件小事（5 分鐘實測）

在動手寫程式之前，先用實機確認這兩點，可以讓第一版 APK 直接命中最佳解、不走冤枉路：

1. **確認關閉 Galaxy Wearable「電話」通知後，一般電信電話在手錶上的實際表現**：
   * 撥一通一般手機門號電話進來，確認手錶是「完全沒畫面也沒響鈴」，還是「手錶仍會透過藍牙 HFP 正常響鈴與接聽，只有未接來電／通話通知消失」？
   * 若只缺通知與未接提醒 → 模式 A 只需補發通知與未接來電，體驗近乎原生無縫。
   * 若連電信來電畫面也沒了 → 模式 A 的橋接通知需加入高優先級提醒與接聽／掛斷動作按鈕。
2. **擷取一次「手機端」LINE 來電當下的通知結構**：
   * 在手機（而非手錶）執行一次 `adb shell dumpsys notification --noredact` 並篩選 `jp.naver.line.android`（與 `com.samsung.android.incallui`）。
   * 目的：確認您目前手機上 LINE 版本的 `channelId`、`category`、`extras`（姓名放在 `android.title` 還是 `MessagingStyle`）以及 Action 按鈕名稱，確保 `LineNotificationParser` 一次寫準。

---

## 7. 建議開發里程碑（Roadmap）

1. **Phase 1 — 診斷原型與模式 A MVP**
   * 建立專案骨架、`SetupWizardScreen`（權限與 Galaxy Wearable 引導）、`CallNotificationListenerService` 與 `DiagnosticsScreen`。
   * 先用 `DiagnosticsScreen` 直接在手機上抓一通 LINE 來電與一通一般電信來電的完整通知欄位（甚至免再接 ADB）。
   * 完成模式 A 的「電信來電／未接來電橋接」與「防重複狀態機」，上實機驗證。
2. **Phase 2 — LINE 通知強化與模式 B 實驗**
   * 加入「強化 LINE 來電通知」可選開關（持續提醒 + 直接轉發 LINE 接聽／掛斷按鈕）。
   * 實作 `LineTelecomConnectionService`（同時提供 `SELF_MANAGED` 與 `CALL_PROVIDER` 兩個實驗開關），實測 Galaxy Watch Ultra 2 是否可直接以原生通話 UI 顯示 LINE 聯絡人且不影響音訊。
3. **Phase 3 — 穩定度打磨與打包**
   * 加入三星 One UI 防休眠檢查、通知延遲與震動自訂、Release APK 簽章打包。
