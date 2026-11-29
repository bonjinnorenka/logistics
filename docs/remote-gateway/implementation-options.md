# Remote Gateway — 実装方式の比較と推奨（`mc/1.21.1`）

前提となる事実は `architecture-analysis.md` を参照。本書は「既存コードをどこまで変更するか」の
3 案を、**既存コードの変更量 / 実装難易度 / 上流追従性 / テスト容易性**で比較し、推奨案を決める。

---

## 1. 比較の軸と評価方法

| 軸 | 測り方 |
|---|---|
| 既存コードの変更量 | 上流ファイルへの変更が必要な箇所（ファイル数と意図） |
| 実装難易度 | 既存の契約（`ILogisticsNetwork`, `Module`, `PipeBlockEntity`）に乗れるか、乗れない部分は何か |
| 上流追従性 | `git cherry-pick` / `git merge upstream/mc/1.21.1` を繰り返したときの衝突面積 |
| テスト容易性 | 既存の 4 層（unit / feature test / loader contract / resource contract）に追加できるか。既存テストハーネスの再利用可否 |

**重要な前提（コードから確認）**

- 既存の内部契約 `core/lib/network/*` は**同一 Level・同一グラフ**を暗黙の前提にしている
  （`Order.requester` が `BlockPos` のみ、`NetworkRegistry` が `Level` キー、§14 of architecture-analysis）。
- 新しい Gateway は必ずこの前提の**外**に出る（次元跨ぎ・別ネットワーク間）。
- したがって、どの案を選んでも **「Gateway ブロック = グラフの終端」**という新しい境界点を
  どこかに追加することになる。差は「その境界点をどこに置くか」だけである。

---

## 2. 案 A: 独立 Addon として内部 API を利用する

**概要:** 別 MOD（別リポジトリ、`logistics` への依存のみ）が `com.logistics.pipe.*` /
`core.lib.*` を直接 import して Gateway ブロック・モジュールを提供する。上流は無変更。

### 2.1 成立する部分（事実ベース）

| 必要機能 | 利用できる公開/内部 API | 成立 |
|---|---|---|
| 在庫の一括取得 | `ILogisticsNetwork.getAllAvailableItems()`（`ILogisticsNetwork` L53） | ○ |
| 単品の可用数 | `getAvailableAmount(ItemStack)`（L46） | ○ |
| 注文の発行 | `placeOrder(IItemKey, long, BlockPos, FulfillmentMode)`（L68） | ○ |
| 注文の重複防止 | `getOrderedAmountFor(BlockPos, ItemStack)`（L128） | ○ |
| 配送完了/失敗通知の受信 | なし（`notifyDelivery*` は**呼ぶ側**の API。受信側フックは無い） | ✗ |
| 中央側の自動クラフト | `placeOrder` に任意の `IItemKey` を渡せばクラフタが拾う（`available=0` 経路） | ○（ただし進捗を**観測できない**） |
| クラフト可否の事前判定 | `getMissingIngredients(IItemKey, long)`（L118） | ○ |
| アイテムの物流網への投入 | `LogisticsApi.Registry.transport().forceInsert(...)`（`TransportApi`） | ○ |
| モジュールとしてパイプに装着 | `Module` / `DispatchableModule`（`core/lib/pipe/`） | ○（ただしアイテム登録が必要） |
| ブロック/アイテム/BlockEntity の登録 | `DomainBootstrap` + `ServiceLoader`（`core/lib/platform`） | ○ |

### 2.2 成立しない部分

1. **完了・失敗の通知を受け取れない。** 上流は `PipeNetwork.notifyDelivery*` を**呼ぶ**だけで、
   外部リスナー用の拡張点が無い（`ILogisticsNetwork` に listener 登録メソッドが無いことを確認）。
   Addon 側で完成を確認するには「`getOrderedAmountFor` が 0 になったら完了」とポーリングするしかない。
   これでは**部分的に到着した時点（`PARTIAL`）と失敗による解放を区別できない**。
2. **モジュールをアイテムとして配布できない。** `ModuleItem` の生成は `LogisticsPipe.ITEM` の
   静的アイテム表（`LogisticsPipe.java` L437 以降の `INSTANCE.registerItem(...)`）に閉じている。
   Addon が独自 ID で登録しても `PipeTypes` / チェーンシスのモジュール一覧に現れない。
3. **`PipeBlockEntity` の内部状態（`TravelingItem`, `ModuleState`）にアクセスするには
   `common` の実装クラスへ密結合**する必要がある（`ctx.blockEntity()` のキャスト、
   `PipeModuleHelper` など）。これらは `com.logistics.api` ではなく `common` の内部。
4. **次元を跨ぐ会計の置き場所が無い。** 上流の `Order` に Level が無いため、
   Addon 側の `BlockEntity` が自前で「配送 ID → 状態」を持つ必要がある。それは可能だが、
   **上流の in-transit 会計と二重管理**になる。両者の不整合を検出する API が無い。
5. **インタフェース変更で沈黙破壊される。** `ILogisticsNetwork` は `default` メソッド追加が多いが、
   既存メソッドのシグネチャ変更（例: `notifyDelivery` の引数追加）はコンパイル時にしか検出できない。
   上流の `ILogisticsNetwork` は 568 行、活発に変更されている（最近の 1.21.1 コミットは dependabot 中心だが、
   26.x で活発）。

### 2.3 評価

| 軸 | 評価 | 根拠 |
|---|---|---|
| 既存コードの変更量 | **0 ファイル** | 上流無変更 |
| 実装難易度 | **高** | 完了通知の欠落をポーリングで代替。クラフト進捗も不可視 |
| 上流追従性 | **高（ただし壊れやすい）** | 衝突はゼロ。しかし内部 API 変更で Addon がコンパイル不能/沈黙バグ |
| テスト容易性 | **中** | Addon 側で独自に GameTest を用意する必要。上流の `common/src/gametest` ハーネス（共有ボディ→各ローダー登録）を再利用できない |

---

## 3. 案 B: 本体に最小限の拡張 API を追加し、Gateway を Addon として実装

**概要:** 上流に「Gateway のための小さな契約」だけを追加し、実装（ブロック・GUI・転送バッファ）は
別 MOD に置く。

### 3.1 追加する契約（提案の粒度）

`core/lib/network/` に **1 ファイル**程度:

```java
package com.logistics.core.lib.network;

/**
 * Receives lifecycle events for orders this network dispatched.
 * One listener per gateway endpoint; the network never interprets these events itself.
 */
public interface NetworkDeliveryListener {
    /** A delivery this listener started has fully arrived at {@code destination}. */
    default void onDelivered(UUID deliveryId, BlockPos destination, IItemKey item, long amount) {}

    /** A delivery this listener started was lost / refused. */
    default void onDeliveryLost(UUID deliveryId, BlockPos destination, IItemKey item, long amount) {}

    /** The order was cancelled before dispatch (missing ingredients, cancellation). */
    default void onOrderCancelled(UUID orderId, BlockPos requester, IItemKey item, long amount) {}
}
```

さらに `ILogisticsNetwork` に 2 メソッド:

```java
default void addDeliveryListener(NetworkDeliveryListener listener) {}
default void removeDeliveryListener(NetworkDeliveryListener listener) {}
```

`PipeNetwork` に listener リストを持たせ、`notifyDelivery(id, ...)` / `notifyDeliveryFailed(...)` /
`cancelAndNotify(...)` からもれなくイベントを発火させる。

加えて、Gateway がパイプとして装着される場合は **`LogisticsPipe.ITEM` に 1 エントリ**を追加する
（または `PipeTypes` に 1 パイプ種別を追加する）。

### 3.2 変更点の見積り

| 対象 | 変更内容 | 規模 |
|---|---|---|
| `core/lib/network/NetworkDeliveryListener.java` | 新規 | ~30 行 |
| `core/lib/network/ILogisticsNetwork.java` | `addDeliveryListener` / `removeDeliveryListener` の `default` を追加 | +10 行 |
| `pipe/network/PipeNetwork.java` | listener リスト、`notifyDelivery`/`notifyDeliveryFailed`/`notifyDeliveryFailedNoId` の各経路から発火 | +40 行程度 |
| `pipe/network/NetworkController.java` | `cancelAndNotify` から「注文取消」を伝える（既存 `OrderFailureListener` で代替可なら無変更） | 0〜+10 行 |
| `LogisticsPipe.java` | Gateway のアイテム/ブロック 1 種追加（案 B では Addon 側なので**不要**） | 0 |

**いずれの案でも避けられない「上流に触る可能性のある点」:** `PipeNetwork.notifyDelivery*` の
呼び出し箇所。§7.3 で確認した通り、`PipeRuntime` は **配送が入ったネットワーク**の
`notifyDelivery` を呼ぶ。Hub と Edge は別ネットワークなので、Edge への配送完了は Edge 側ネットワークに届く。
Hub 側の注文を完了させるのは `GatewayHubBlockEntity` 自身の役目になる。

### 3.3 評価

| 軸 | 評価 | 根拠 |
|---|---|---|
| 既存コードの変更量 | **小**（2〜3 ファイル、+80 行程度） | 追加は default メソッド中心なので既存の実装クラスを壊さない |
| 実装難易度 | **中** | 完了通知が得られる。クラフト進捗は引き続き不可視（`getAllAvailableItems` と `getAvailableAmount` で代替） |
| 上流追従性 | **中〜高** | `ILogisticsNetwork` は `default` 追加なので cherry-pick 衝突は小さい。`PipeNetwork` への挿入は 1 か所にまとめれば衝突は局所化できる |
| テスト容易性 | **高** | `NetworkDeliveryListener` は純 Java（`IWorldView` フェイクで）単体テスト可能。上流の `MinecraftTestEnvironment` / GameTest 共有ハーネスを Addon 側からも使える（`common/src/gametest` は `logistics_gametest` modid で出荷される。Addon 独自 GameTest は別 modid で登録可能） |

**残る難点:**
- Addon が `PipeBlockEntity` / `PipeContext` に密結合することは避けられない（案 A の 2.2-3 と同じ）。
- 上流を更新するたびに **Addon も同時にビルドし直す必要**がある（バージョン追随は手作業）。

---

## 4. 案 C: Fork 内に Gateway を直接実装する

**概要:** `mc/1.21.1-remote` ブランチ上で、`common/src/main/java/com/logistics/pipe/remote/` に
Gateway のブロック・BlockEntity・モジュール・GUI を直接追加する。上流ファイルへの変更は
「登録表への追記」程度に留める。

### 4.1 追加／変更するファイル（概算）

**新規（`common/src/main`）**

| パス | 内容 | 概算 |
|---|---|---|
| `pipe/remote/RemoteGatewayLink.java` | Hub↔Edge の 1 対 1 リンク定義（level key, BlockPos, ペア ID） | 80 |
| `pipe/remote/GatewayPairRegistry.java` | ペア ID → Hub/Edge のサーバ側レジストリ（再起動後に再構築） | 150 |
| `pipe/remote/HubGatewayBlockEntity.java` | Hub 側：在庫キャッシュ、注文委譲、受入バッファ | 400 |
| `pipe/remote/EdgeGatewayBlockEntity.java` | Edge 側：在庫ビュー、注文送信、転送キュー | 350 |
| `pipe/remote/RemoteOrder.java` | `orderId`（Hub側 UUID）と Edge 発注 ID の対応レコード | 60 |
| `pipe/remote/GatewayTransferBuffer.java` | 転送中のアイテム（traveling 相当）の直列化と進行 | 200 |
| `pipe/remote/HubStockCache.java` | Hub の在庫スナップショット（`getAllAvailableItems` のスナップショット保持） | 120 |
| `pipe/remote/RemoteInventoryView.java` | Edge 側 GUI / Requester に見せる在庫ビュー | 120 |
| `pipe/block/HubGatewayBlock.java` + `EdgeGatewayBlock.java` | ブロック（`PipeBlock` 派生でパイプ隣接でネットワーク参加） | 各 100 |
| `pipe/remote/RemoteGatewayMenus.java` / screens（`common/src/client`） | 設定 GUI（ペア ID 入力、在庫検索、注文ボタン） | 400 |
| `pipe/network/packet/Remote*.java` | 在庫検索、注文、ペアリングのクライアント→サーバ パケット | 200 |
| `remote/` のテスト（`common/src/test`, `common/src/gametest`） | 単体 + GameTest ボディ | 600+ |

**既存ファイルへの変更（侵襲点）**

| ファイル | 変更 | 侵襲度 |
|---|---|---|
| `LogisticsPipe.java` | `ITEM.*_MODULE` / `BLOCK.*_GATEWAY` / `BLOCK_ENTITY` の登録追加 | 低（追記のみ） |
| `LogisticsPipe.java`（`register()` 内） | 何もなし（`PipeTypes` に依存しない場合） | — |
| `PipeTypes.java`（パイプとして実装する場合） | 2 パイプ種別追加 | 低 |
| `common/src/client/...` | スクリーン登録 | 低 |
| `neoforge` / `fabric` | パケット登録の追加 | 低 |
| `LogisticsResources` 的なリソース契約テスト | blockstate/model/lang の追加 | 低（ただし**必ず**テストが落ちるので追随が必要） |

**上流ファイルのロジック変更:** 原則 **0**。Gateway は `PipeBlockEntity` を派生せず、
`BaseBlockEntity` + 隣接パイプの `ILogisticsNetwork` 参照で動く設計にする。

### 4.2 評価

| 軸 | 評価 | 根拠 |
|---|---|---|
| 既存コードの変更量 | **中**（登録系の追記のみ、ロジック変更 0） | ただし**新規コード量は最大**（~2,500 行 + テスト） |
| 実装難易度 | **中** | 内部型に直接アクセスできる。`PipeBlockEntity` の内部を参照する必要は最小限。GUI とパケットが必要 |
| 上流追従性 | **低〜中** | `LogisticsPipe.java` の登録ブロックは**上流が頻繁に変更する**（アイテム追加・エイリアス追加）。毎リリースで衝突が起きる。追加ファイルは衝突しない（上流に存在しないパスなので） |
| テスト容易性 | **高** | 既存 4 層すべてに追加可能。`NetworkIntegrationGameTestBody`（L262 `testProviderDeliversItemToRequester`）と同じパターンで Hub/Edge の配送を検証できる |

### 4.3 上流追従性の内訳（重要）

| 上流で起きること | 案 C の影響 |
|---|---|
| 新アイテム/ブロックの追加（`LogisticsPipe.java` の登録表） | 追加行の周辺で **軽微な衝突**。手で解消可能 |
| `PipeBlockEntity` / `PipeContext` の API 変更 | Gateway が依存している場合 **コンパイルエラー**（検出容易） |
| `ILogisticsNetwork` のメソッド追加（default） | 影響なし |
| `ILogisticsNetwork` のメソッド変更 | Gateway が実装していれば追従必要 |
| **上流が本体に Gateway 相当を実装** | 案 C は「重複実装」になる。integration 方針の再検討が必要 |
| リソース契約テストの追加 | blockstate/model/lang が不足すると **テストが落ちる**（望ましい検出） |

---

## 5. 比較表

| 観点 | A: 独立 Addon（内部 API） | B: 最小拡張 API + Addon | C: Fork 内直接実装（推奨） |
|---|---|---|---|
| 上流への変更ファイル数 | 0 | 2〜3 | 3〜5（**追記のみ**） |
| 上流への変更行数 | 0 | 約 +80 | 約 +40（登録） |
| 新規実装量 | 大（ただし完了通知が作れない） | 大 | 最大（GUI 込み） |
| 完了・失敗通知 | ✗ ポーリング | ○ | ○（内部で直接） |
| クラフト進捗の可視化 | ✗ | △ | △（`getAllAvailableItems` と `getAvailableAmount` で代替） |
| アイテム増殖/消失リスク | Addon 側で完結、検証は Addon の責務 | 同左 | 同左。だが GameTest ハーネスが使えるので**検証しやすい** |
| 上流追従の手間 | 低（衝突なし）だが**沈黙破壊** | 低〜中（default 追加なら衝突小） | 中（登録表の衝突）。だが**コンパイル/テストで検出** |
| 配布 | Addon を別 JAR | Addon を別 JAR | フォーク JAR（上流と共存不可） |
| テスト層 | 独自 | 上流ハーネス併用可 | 上流の全 4 層 |
| 変更理由の分離 | 上流に存在しない | 上流に少量 | 上流に**登録のみ** |

---

## 6. 推奨: 案 C（Fork 内直接実装）— ただし「侵襲ゼロ」を設計制約にする

### 6.1 推奨理由

1. **完了通知問題が消える。** Hub Gateway は自分の `BlockEntity` 内で
   `ILogisticsNetwork.placeOrder` → 進捗は `getOrderedAmountFor` で読める。加えて Gateway 自身が
   Hub 側パイプの隣にあり、**到着物（APS）は隣接インベントリ経由で直接受け取れる**ので、
   `notifyDelivery` の捕捉に依存しない設計が可能（`SinkModule` の隣接インベントリ受け取りと同じ仕組み）。
2. **新規コードのパスが上流に存在しない**ため、`common/.../pipe/remote/` 以下の追加は
   **構造的に衝突しない**。衝突は登録表に閉じ込められる。
3. **既存 GameTest ハーネスをそのまま使える。** `common/src/gametest` の共有ボディ →
   `fabric` / `neoforge` の薄い登録クラス、という流れをそのまま踏襲できる（`TESTING.md` 記載手順）。
   インフラの再発明をしない。
4. **要求仕様の「完全なネットワーク統合は目指さない」に最も整合する。** Gateway はグラフの終端として
   実装すれば、`NetworkGraph` を触らずに済む（`INetworkGraph` に手を入れない）。
5. **要求仕様の「ゲートウェイ破壊時にアイテムを失わない」を満たしやすい。** `PipeBlockEntity.dropItem`
   （L351）と同様のドロップ処理を Gateway の `onRemove` に実装できる。

### 6.2 案 B を採らない理由

- 案 B の価値は「Addon として配布」だが、今回の要求は **Fork 内開発（`mc/1.21.1-remote`）**であり、
  配布主体はフォークの JAR になる。Addon 化すると、`PipeBlockEntity` / `PipeContext` への
  密結合が結局残るうえに、上流と Addon のバージョン同期という**別の保守コスト**が増える。
- ただし**案 C で作った Gateway が上流に送れる価値のある拡張点（例: `NetworkDeliveryListener`）が
  後から必要になった場合、案 B に移行できる形で設計する**（`remote/` 内から `pipe/network` の
  内部型へ手を伸ばさない）。

### 6.3 案 A を採らない理由

- 完了・失敗通知が取得できない（`NetworkDeliveryListener` 相当が存在しない）。
  ポーリングは `PARTIAL` の途中経過と失敗を区別できないため、「アイテム消失防止」という
  要求仕様の最重要項目を満たす設計が成立しない。

### 6.4 「侵襲ゼロ」を保つための追加制約（案 C の設計制約）

1. `com.logistics.pipe.network` の既存クラス（`NetworkController`, `PipeNetwork`, `NetworkRegistry`,
   `SinkResolver`, `JobCoordinator`）は**変更しない**。
2. `core/lib/network/*` の既存インタフェースも**変更しない**（新規追加もしない。案 C では不要）。
3. `PipeBlockEntity` / `PipeContext` は**参照のみ**（サブクラス化・フィールド追加をしない）。
4. 上流ファイルへの書き込みは「登録表への追記」と「リソース（blockstate/model/lang）」のみ。
5. `common` 固有の変更は `LogisticsPipe`（登録）と `LogisticsRemote`（新規 `DomainBootstrap`）に限定する。
   `DomainBootstrap` は `ServiceLoader`（`common/src/main/resources/META-INF/services/...`）に
   1 行追加するだけで済む（`docs/agents/architecture.md`「Adding a domain」手順）。

> **注意:** 上記 5 の ServiceLoader 行追加は `common/src/main/resources/META-INF/services/com.logistics.core.bootstrap.DomainBootstrap`
> への 1 行追記であり、**上流の同ファイルを変更する**。これは避けられない（ドメイン登録の唯一の入口）。
> 衝突は「末尾に 1 行」なので解消は自明。

---

## 7. 推奨案の変更予定ファイル / 新規追加ファイル / 侵襲度 / ブロッカー

詳細は `proposed-design.md` と `implementation-roadmap.md` に置く。ここでは一覧のみ。

### 7.1 変更予定ファイル（既存）

| ファイル | 変更内容 | 侵襲度 | 衝突リスク |
|---|---|---|---|
| `common/src/main/resources/META-INF/services/com.logistics.core.bootstrap.DomainBootstrap` | 末尾に `com.logistics.LogisticsRemote` を1行追加 | **極小** | 低（末尾追記） |
| `common/src/main/java/com/logistics/LogisticsPipe.java` | `BLOCK.*`（Hub/Edge）、`ITEM.*`（モジュール型にする場合）、`BLOCK_ENTITY.*` の登録を追記 | **小** | 中（登録表は上流で毎リリース伸びる） |
| `common/src/main/resources/assets/logistics/lang/en_us.json` | 翻訳キー追記 | 小（末尾） | 中（上流が頻繁に追記） |
| `common/src/main/resources/assets/logistics/blockstates/*.json`, `models/block/*.json`, `textures/` | ブロックの見た目 | 新規ファイル主体 | 低（新規パス） |
| `common/src/main/resources/data/logistics/recipe/*.json` | レシピ | 新規ファイル | 低 |
| `neoforge/src/main/java/com/logistics/neoforge/NeoForgePacketRegistration.java` | パケット登録（GUI を実装する場合） | 小 | 中 |
| `fabric/src/main/java/com/logistics/fabric/FabricPacketRegistration.java`（相当ファイル） | 同上。**今回の対象外**（Fabric 動作保証しない） | — | — |

### 7.2 新規追加ファイル（`common/src/main`）

```
com/logistics/pipe/remote/
  ├─ GatewayLink.java              // (levelKey, hubPos, edgePos, pairId) の不変レコード
  ├─ GatewayPairRegistry.java      // サーバ側: pairId → Hub/Edge の解決。NetworkRegistry 非依存
  ├─ HubGatewayBlockEntity.java    // Hub 側の状態とロジック
  ├─ EdgeGatewayBlockEntity.java   // Edge 側の状態とロジック
  ├─ HubStockCache.java            // Hub 在庫スナップショットと更新時刻
  ├─ RemoteOrderTable.java         // (edgeOrderId ↔ hubOrderId) の対応と状態
  ├─ GatewayTransferBuffer.java    // 転送途中アイテムのシリアライズ可能なバッファ
  ├─ RemoteAccessControl.java      // 誰がこのペアを操作できるか
  ├─ RemoteInventoryView.java      // Edge に出す在庫（IItemStorage 風）
  ├─ HubGatewayBlock.java / EdgeGatewayBlock.java
  └─ RemoteGatewayMenus.java       // (common/src/client 側に画面)
```

**上流に存在しないパス**なので、構造的に衝突しない。

### 7.3 実装上のブロッカー（事前に把握すべきもの）

| # | ブロッカー | 根拠 | 回避策 / 影響 |
|---|---|---|---|
| B1 | 上流に「外部から注文の完了/失敗を購読する」機構が無い | `ILogisticsNetwork` に listener API が無い（§1） | Hub Gateway は **隣接インベントリ受け取り**を前提にする。`SinkModule` と同じ経路で `notifyDelivery` を自然に発生させ、`getOrderedAmountFor` で残数を観測 |
| B2 | `Order.requester` が `BlockPos` のみで次元を区別できない | `Order.java` L12 | Gateway ペア ID を別軸のキーとして自前で持つ。上流の `Order` には**次元を載せない** |
| B3 | `NetworkRegistry` は `Level` キーの静的マップで、ネットワーク UUID は永続化されない | `NetworkRegistry.java` L32-33 | Gateway は `PipeNetwork.getId()` に依存せず、**パイプ位置と隣接パイプから都度 `getNetwork`** で解決する |
| B4 | ネットワーク分割後、Gateway が古い `PipeNetwork` を掴む恐れ | `NetworkRegistry.requestReregistration`（L509）はパイプのみ nudge | Gateway BlockEntity は **毎 tick `NetworkRegistry.getNetwork(level, neighborPipePos)` で解決し直す**（キャッシュ禁止）かつ `NetworkTopologyListener` を実装する |
| B5 | `PipeBlockEntity.setRemoved()` はチャンクローダー解除でも呼ばれる | `PipeBlockEntity.java` L369-372 のコメント | 破棄処理は `onRemove`（ブロック破壊時）にのみ置く。チャンクローダー解除では**状態を保存するだけ** |
| B6 | 上流の `PipeRuntime` は、アイテムが入ったネットワークで `notifyDelivery` を呼ぶ | `PipeRuntime.java` L494-501 | Edge 側で受領した時点で Edge 側の会計は自動で閉じる。Hub 側の注文は Hub Gateway が**自分で**閉じる（二重会計を分離） |
| B7 | `ILogisticsNetwork.getAllAvailableItems()` は `Map<ItemStack, Long>` で、クラフタは 0 として混ざる | `NetworkController.getAllAvailableItems`（L757-767） | 「クラフト可能」の区別は `getAvailableAmount(item) == Long.MAX_VALUE` では**取れない**（合算時に 0 加算）。Hub 側で `available == 0` の供給点だけを見る API が無いため、**クラフト可否は `getMissingIngredients` をアイテム単位で呼んで判定する**（コスト要検証） |
| B8 | アイテムの `IItemKey` はデータコンポーネント込み | `ItemStorageLookup.of(ItemStack)` | 転送バッファの NBT には `ItemStack.CODEC` を使う（`ProviderModule` L271-275 と同じ手法） |
| B9 | 登録表 `LogisticsPipe.java` は上流で頻繁に伸びる | `git log --oneline upstream/mc/1.21.1` | 追記は**ファイル末尾の専用セクション**にまとめ、`<<<<<<<` 衝突を手で解消しやすくする |
| B10 | `pipe` → 他ドメイン import は禁止（Domain Isolation） | `CLAUDE.md`「Domain Isolation Rules」 | Gateway は `pipe` ドメイン内（`com.logistics.pipe.remote`）に置き、`automation`/`power` を import しない。GUI は `pipe/ui` パターンに倣う |

### 7.4 ブロッカーではないが留意すべき点

- **`RemoteInventoryView` は上流の `IItemStorage` を実装してよい**（`core.lib.storage` は契約層）。
  これにより Edge 側の Provider/Supplier が「Hub の在庫」を通常の棚として見られる可能性があるが、
  これは要求仕様の「Edge 側の在庫は Hub に公開しない」と「Hub の在庫を Edge から検索できる」の
  **非対称**を保ったまま実装する必要がある。
- **GUI は `MenuType` 登録 + サーバ側 `ScreenHandler` + `common/src/client` の画面**が必要
  （既存の `RequesterScreenHandler` 等が参照実装）。`neoforge` 側は `NeoForgeClientSetup` に登録追記。
  今回の作業制約「機能実装にはまだ着手しない」により、これらはロードマップ側で分割する。
