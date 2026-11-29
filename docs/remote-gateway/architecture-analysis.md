# Remote Gateway — 既存アーキテクチャ調査（`mc/1.21.1`）

本ドキュメントは `mc/1.21.1` の実ソースコードを読んで得た事実のみを記述する。
推定・将来設計は「proposed-design.md」「implementation-options.md」に分離し、本書では
「**事実（コードで確認）**」と「**推定（コードから導かれるが明示的には書かれていない）**」を明示する。

## 0. 調査対象の固定

| 項目 | 値 | 確認方法 |
|---|---|---|
| Upstream | `https://github.com/Indemnity83/logistics` | `gh api repos/Indemnity83/logistics` |
| 調査ブランチ | `mc/1.21.1`（upstream 追従） | `git branch -vv` |
| ベースコミット | `55a6c89a468fae1924510365d51f2bf384092aab` | `git log -1 upstream/mc/1.21.1` |
| ベースコミット日時 | 2026-11-25 10:04:45 +0000 | 同上 |
| Minecraft | 1.21.1 | `gradle.properties: minecraft_version` |
| NeoForge | 21.1.228 | `gradle.properties: neoforge_version` |
| Java | 21（`java_version=21`、toolchain） | `gradle.properties` |
| 既定（main）ブランチ | `mc/26.3` | `gh api repos/Indemnity83/logistics --jq .default_branch` |

> **重要:** 本リポジトリの既定ブランチは `mc/26.3` であり、その実装は 1.21.1 版と**異なる**。
> 特に GameTest 登録方式（1.21.1 は反射ベース、26.x はデータ駆動 `DeferredRegister`）と
> ケーブル描画は分岐している。本書は `mc/1.21.1` のコードのみを根拠とし、他ブランチの
> コードを混同しない。パス表記はすべて `mc/1.21.1` のツリー内である。

モジュール構成（`settings.gradle`）:

```
include 'common', 'fabric', 'neoforge'
```

- `common` — ローダー非依存の本体ロジック、ブロック/アイテム、パイプ、ネットワーク層
- `fabric` — Fabric アダプタ（`common/src/main` の Java を Loom で remap して取り込む）
- `neoforge` — NeoForge アダプタ（`common/src/main` の Java をソースで取り込む。`neoforge/build.gradle` の `tasks.named('compileJava')` が `configurations.commonClientJava` を追加）

Java ソース総数（`git ls-files` 時点）: `common` 552 / 全モジュール 1,215 ファイル。
うち物流ドメインは `common/src/main/java/com/logistics/pipe/`（約 130 ファイル, `ui/` 含む）と
`common/src/main/java/com/logistics/core/lib/network/`（18 ファイル）。

---

## 1. 中核データモデル（`com.logistics.core.lib.network`）

物流ネットワークの「契約層」。`PipeNetwork` などの実装ではなく、このインタフェース群に
モジュールが依存する（Dependency Inversion）。**ゲートウェイを実装する場合、最も再利用しやすい層はここ**。

| 型 | パス | 役割 |
|---|---|---|
| `ILogisticsNetwork` | `core/lib/network/ILogisticsNetwork.java` | モジュールから見たネットワーク API（供給登録・注文・通知・シンク・衛星・エネルギー・経路） |
| `IWorldView` | `core/lib/network/IWorldView.java` | 世界操作の抽象（`dispatch`, `matchesSinkFilter`, `sinkHasRoomFor`, `energyStorageAt`, `broadcastAlert`, `gameTime`）。テスト用フェイクを差せる |
| `Order` | `core/lib/network/Order.java` | 常設注文 `(id, item, amount, requester, fulfillmentMode)`（record） |
| `ItemRequest` | `core/lib/network/ItemRequest.java` | ジョブ送信用の要求（`item, amount, destination, fulfillmentMode`） |
| `NetworkCommand` | `core/lib/network/NetworkCommand.java` | sealed: `ExtractCommand` / `InsertCrafterInputsCommand` / `DeliverCommand` |
| `ProviderCanFulfill` | `core/lib/network/ProviderCanFulfill.java` | 動的プロバイダ（クラフタ等）の「作れるか」コールバック |
| `IngredientChecker` | `core/lib/network/IngredientChecker.java` | 材料の再帰チェック（共有 claimed コンテキスト） |
| `CrafterSnapshot` | `core/lib/network/CrafterSnapshot.java` | クラフタの出力・レシピ材料・バッファ容量スナップショット |
| `PlanningView` | `core/lib/network/PlanningView.java` | 計画器が見る読み取り専用ビュー（`SupplyPoint`） |
| `FulfillmentMode` | `core/lib/network/FulfillmentMode.java` | `PARTIAL` / `FULL` |
| `NetworkGraph` / `INetworkGraph` | `core/lib/network/NetworkGraph.java` | 純粋 Java のトポロジ＋BFS 経路（次ホップ表・距離表、LRU 64 件） |
| `StrayClaim` | `core/lib/network/StrayClaim.java` | 迷子アイテムを生きた注文に再接続した結果 |

`ILogisticsNetwork` の主要メソッド（行番号は本ベースコミット）:

| メソッド | 行 |
|---|---|
| `registerSupply(BlockPos, Map<IItemKey,Long>, int priority)` | L38 |
| `getAvailableAmount(ItemStack)` | L46 |
| `getAllAvailableItems()` | L53 |
| `placeOrder(IItemKey, long, BlockPos, FulfillmentMode)` | L68 |
| `cancelOrder(UUID)` | L87 |
| `registerProviderCheck` / `unregisterProviderCheck` | L96 / L104 |
| `getMissingIngredients(IItemKey, long)` | L118 |
| `getOrderedAmountFor(BlockPos, ItemStack)` | L128 |
| `notifyDelivery(...)` / `notifyDelivery(UUID, ...)` | L139 / L149 |
| `notifyDeliveryFailed(UUID, ...)` / `notifyDeliveryFailedNoId(...)` | L162 / L174 |
| `registerSink` / `registerSinkInterest` / `registerGenericSinkInterest` | L321 / L335 / L347 |
| `findSinkFor(ItemStack)` / `findSinkFor(ItemStack, BlockPos)` / `findSinkWithRoomFor(...)` | L366 / L379 / L394 |
| `claimStrayDelivery(ItemStack, BlockPos, BlockPos)` | L446 |
| `registerSatellite` / `findSatellite` / `getAvailableSatelliteIds` | L459 / L477 / L484 |
| `registerEnergySource` / `consumeEnergy` / `isPowered` | L496 / L513 / L521 |
| `getNextHop` / `findPath` | L533 / L543 |
| `getMembers` / `size` / `contains` | L560 / L567 / L553 |

**事実:** `ILogisticsNetwork` には**在庫の一括列挙**（`getAllAvailableItems()`, L53、戻り値
`Map<ItemStack, Long>`）と**単品の利用可能数**（`getAvailableAmount`, L46）が既にある。
一方、**「どのクラフタがどのアイテムを作れるか」を外部から列挙する API は存在しない**。
クラフタは `registerSupply(pos, {output → 0}, 5)` という「available=0 はオンデマンド製造」規約で
間接的に表現される（`CraftingModule.updateCrafterSupply`, L768）。

---

## 2. ネットワークの生成・破棄・再構築（`com.logistics.pipe.network`）

### 2.1 実装クラス

```
PipeNetwork (implements ILogisticsNetwork)   ← Minecraft 側ファサード、197 行
 ├─ NetworkController (implements PlanningView)  ← 供給表・注文キュー・予約・材料チェック（867 行, 純 Java）
 ├─ FluidOrderBook                                ← 流体用の並行会計（別系統）
 ├─ JobCoordinator (implements NetworkController.OrderFailureListener)
 ├─ SinkResolver                                  ← シンク登録・解決（パッケージ private）
 ├─ INetworkGraph (NetworkGraph)                  ← トポロジ・経路
 └─ IWorldView (MinecraftWorldView)               ← 世界操作
```

`PipeNetwork` のコンストラクタ（L63）で `controller`, `fluidOrderBook`, `jobCoordinator`,
`sinkResolver` を生成し、`controller.setOrderFailureListener(...)`（L71）で失敗通知を
`jobCoordinator.onOrderFailed` → `worldView.broadcastAlert` に接続している。**これが「配送失敗の通知」の起点**。

### 2.2 生成（`NetworkRegistry`）

`NetworkRegistry` はレベルごとの静的レジストリ（`Map<Level, Map<UUID, PipeNetwork>>` と
`Map<Level, Map<BlockPos, UUID>>`、L32-33）。サーバ側のみ動作（`level.isClientSide()` で `null`）。

| 処理 | メソッド | 行 | 呼び出し元（コードから確認） |
|---|---|---|---|
| 生成/参加/合流 | `getOrCreateNetwork(Level, BlockPos)` | L39 | 各モジュールの `onTick`/`onDispatch` 内で `NetworkRegistry.getOrCreateNetwork(ctx.world(), ctx.pos())` |
| 近傍探索 | `findNeighborNetworks` → `scanImmediateNeighbors` → `findConnectedUnmappedPipes` | L87-105 | `getOrCreateNetwork` |
| 新規作成 | `createNewNetwork` → `new PipeNetwork(UUID.randomUUID(), new NetworkGraph(), new MinecraftWorldView(level))` | L150-166 | `createOrJoinNetwork` |
| 合流 | `mergeNetworks` → `baseNetwork.merge(other)` | L297-318 | 近傍ネットワークが 2 つ以上あるとき |
| 破棄 | `removePipe(Level, BlockPos)` | L210 | `PipeBlockEntity.onPipeRemoved`（L389） |
| 分割 | `checkNetworkSplit` → `floodFill` → `createNetworksFromComponents` → `requestReregistration` | L348-530 | `removePipe` 内 |
| レベル破棄 | `clearLevel(Level)` | L563 | `NeoForgeNetworkTickHandler.onLevelUnload`（`LevelEvent.Unload`）/ Fabric は**ケーブルのみ**（後述） |
| 毎tick | `tickNetworks(MinecraftServer)` → `tickNetworks(Level)` → `network.tick(gameTime)` | L264 / L273 / L286 | `NeoForgeNetworkTickHandler.onServerTick`（`ServerTickEvent.Post`） |

**事実（重要）:** ネットワークの「ID」は `UUID.randomUUID()` で生成され、**NBT に永続化されない**
（`PipeNetwork` に可視フィールドはあるが `saveLogisticsData` には書かれない）。
サーバ再起動時は `NetworkRegistry` の静的マップが空のため、パイプの `onTick` が呼ぶ
`getOrCreateNetwork` から**必要に応じて作り直される**。これは「遅延再構築」モデルである。

**事実（重要）:** `NetworkRegistry.requestReregistration`（L509）は、分割後に新しい
`PipeNetwork` を作り直したとき、`PipeBlockEntity.setLastConnectionsMask(-1)` と
`invalidateConnectionCache()` を**パイプ本体にのみ**打ち、隣接ブロックには
`NetworkTopologyListener.onNetworkTopologyChanged()`（`core/lib/network/NetworkTopologyListener.java`）
を投げる。パイプのモジュール（Provider 等）は次のスキャンで再登録する。

> **推定:** ゲートウェイのブロックエンティティが `NetworkTopologyListener` を実装しないと、
> ネットワーク分割／合流後に古い `PipeNetwork` インスタンスを掴んだままになり得る。
> 後述の設計では明示的に実装を要求する。

### 2.3 毎tick のディスパッチ

`PipeNetwork.tick(long)`（L358）→ `tickDispatch()`（L369）→ `drainDispatch()`（L383）。
`drainDispatch` は `NetworkCommandExecutor` を通して `ExtractCommand` を実行し、
成功なら `controller.recordDispatched(orderId, itemsHandled)`、`isDeferred()` なら
`releaseReservations` + `deferProvider`、失敗なら `markSupplyUnavailable` を呼ぶ（L389-413）。
`tick()` は最後に `jobCoordinator.tick(controller)` を呼ぶ（L380）。

`NetworkController.nextDispatchable()`（L276）は注文キューを FIFO に走査し、
`tryDispatchFrom`（L339）で以下を判定する:

- `supply.available == 0` → **オンデマンド製造**（クラフタ）。`getMissingIngredients` で材料チェーンを検証し、
  不足なら `cancelAndNotify`（L813）で注文を捨て、`failureListener` に通知。
- `supply.available > 0` → 実在庫。`reservationManager.effectiveAvailable(provider, item, raw)`（`ReservationManager.java` L163）で
  「生の在庫 − 生きている予約」を算出。
  - 全量充足 → `reservationManager.reserve(orderId, provider, requester, item, amount, true)`（**ハード予約**）→ `DispatchCommand`
  - 部分充足 → `FulfillmentMode.FULL` なら全体在庫を確認し不足なら待機。クラフタが併存する場合のみ材料チェック。その後部分予約 + `DispatchCommand`

**優先度規約（事実）:**
- 供給プライオリティ: 実在庫 `SUPPLY_PRIORITY = 1`（`ProviderModule.java` L107）、クラフタ `CRAFTER_PRIORITY = 5`
  （`CraftingModule.java` L108）、プロセス製造 `PROCESS_PRIORITY`（`ProcessModule.java` L389 付近）。
  数値が**小さい方が優先**（`NetworkController.BASE_ORDER`, L76-78）。
- 同優先度は `RoutingPreference.among(requester, hopDistance)`（`core/lib/network/RoutingPreference.java`）で
  「要求元から近い方 → BlockPos が positive な方」。
- シンクプライオリティ（`pipe/modules/SinkPriority.java` を参照、`ILogisticsNetwork` L314-316 のコメント）:
  `0=default-route, 1=mod-based, 2=enchantment, 4=terminus, 5=item-sink filter, 10=passive-supplier`。
  **数値が大きい方が優先**（`SinkResolver.select`, L207-221）。

---

## 3. Provider の在庫公開

**クラス:** `common/src/main/java/com/logistics/pipe/modules/ProviderModule.java`（725 行）
**付与先:** `PipeTypes.PROVIDER_LOGISTICS_PIPE`（L52-55, `new NetworkRouterModule(), new ProviderModule(8,1)`）、
チェーンシス用 `LogisticsPipe.ITEM.PROVIDER_MODULE` / `PROVIDER_MODULE_MKII`（`LogisticsPipe.java` L449-452）。

### 3.1 呼び出し経路

```
PipeBlockEntity.tick(Level, BlockPos, BlockState, PipeBlockEntity)     // pipe/block/entity/PipeBlockEntity.java L333
 └─ PipeRuntime.tick(...)                                             // pipe/runtime/PipeRuntime.java L125
     └─ ctx.pipe().onTick(ctx.pipeContext())                          // PipeRuntime L131
         └─ ProviderModule.onTick(PipeContext)                        // ProviderModule.java L236
             ├─ 6 tick ごと: scanAndUpdateSupply(ctx)                 // L240-241, L541
             │    ├─ ctx.getInventoryConnections()                    // 隣接インベントリ面
             │    ├─ aggregateInventoryItems(...)                     // L562: モードでスロットを間引く
             │    ├─ croppedView / extractableContents                // L706 / L682: 「実際に取り出せるものだけ」を広告
             │    ├─ loadQueue(ctx).getReservations() を差し引く      // L572-584: 二重計上防止
             │    └─ network.registerSupply(ctx.pos(), toKeyMap(...), SUPPLY_PRIORITY)   // L553
             └─ 6 tick ごと: processDispatchQueue(ctx)                // L242, L293
```

### 3.2 在庫の「公開」の実体

- 広告されるのは `Map<IItemKey, Long>`、キーは `ItemStorageLookup.of(ItemStack)`（データコンポーネント込み）。
- モード `ProviderMode`（L120-146）: `SUPPLY` / `RESERVE` / `GUARDED` / `SEEDED` / `SAMPLE`。
  文献通り「スロット単位の間引き」は `CroppedItemStorage` と `extractableContents` で行われる。
- フィルタ（`FILTER_ITEMS`, L95-96）と反転（`FILTER_INVERTED`, L96）でアイテム単位の除外。
- **事実:** `registerSupply` は「その位置の既存エントリを全削除 → 新規追加」の置換セマンティクス
  （`NetworkController.registerSupply`, L148-162）。したがって提供者は毎スキャンで**全量を貼り直す**必要がある。

### 3.3 ディスパッチ（`onDispatch`）

```java
public long onDispatch(PipeContext ctx, BlockPos requester, IItemKey item, long amount, UUID deliveryId) // L255
```
- フィルタで除外されるか、隣接インベントリが無ければ `0` を返す。
- それ以外は `enqueueDispatch`（L266）で `ProviderDispatchQueue` に積み、**`amount` をそのまま返す**（L263）。
  → **「約束」を返す非同期モデル**。実抽出は `processDispatchQueue`（L293）が 6 tick ごとに
  `itemLimit` / `stackLimit` の二重上限で行う。
- 抽出できない場合は `network.notifyDeliveryFailed(deliveryId, requester, item, remaining)`（L346）または
  `notifyDeliveryFailedNoId(...)`（L348）を呼んでキュー先頭を捨てる。
- `TravelingItem` に `setDeliveryId(head.deliveryId())` を付け（L331）、`ctx.pipeAccess().forceAddItem(traveling, extraction.dir())`（L332）で注入。
- 抽出の前に `ctx.consumeEnergy(RF_PER_ITEM * planned.amount())`（L314, `RF_PER_ITEM=2`）を支払う。
  支払えない場合は抽出せず break する（在庫は機械側に残る）。

`ProviderDispatchQueue`（`pipe/modules/ProviderDispatchQueue.java`）は NBT キー `dispatch_queue`
（L98, L455-498）で `PipeContext.moduleState(this)` に永続化される。

**事実:** 提供者のディスパッチキューは**パイプの NBT** に入る一方、ネットワーク側の注文・予約・
in-transit 会計（`NetworkController`）は**メモリのみ**で永続化されない。再起動時は両者が食い違う。
（後述 §9）

---

## 4. Requester の在庫検索・注文

**クラス:** `common/src/main/java/com/logistics/pipe/modules/RequesterModule.java`（359 行）

| 経路 | メソッド | 行 | 内容 |
|---|---|---|---|
| 自動（定期補充） | `onTick` → `processRequests` | L62 / L143 | 20 tick ごと。設定スロット（最大 9, `MAX_REQUEST_SLOTS=9`）を走査。1 サイクル 1 件のみ |
| 手動（GUI） | `requestItem(PipeContext, ItemStack, int)` | L287 | `RequestItemPacket`（`pipe/network/packet/RequestItemPacket.java` L42）→ `PipeModuleHelper.withModule(...)` |

### 4.1 自動経路の判定

```java
long alreadyOrdered = network.getOrderedAmountFor(ctx.pos(), stack);   // L171
long needed  = config.amount() - alreadyOrdered;
long clamped = Math.min(needed, MAX_REQUEST_AMOUNT);                   // MAX_REQUEST_AMOUNT = 576 (L57)
if (clamped > 0) {
    if (!network.consumeEnergy(RF_PER_REQUEST)) return;                // 10 RF (L59)
    network.placeOrder(ItemStorageLookup.of(stack), clamped, ctx.pos()); // PARTIAL
    break;
}
```
→ 自動経路は **`getOrderedAmountFor` による「注文中量」差し引きで重複注文を防いでいる**。
これはそのまま「Edge を Requester として使う」場合の重複防止策になる。

### 4.2 手動経路の事前検証（`FULL` 注文）

```java
long available = network.getAvailableAmount(stack);                    // L309
if (available == 0) { sendOrderFailure(... "not available in network"); return; }
if (available != Long.MAX_VALUE && available < amount) { sendOrderFailure(...); return; }
if (available == Long.MAX_VALUE) {                                     // クラフタが存在する
    List<IItemKey> missing = network.getMissingIngredients(key, amount); // L327
    if (!missing.isEmpty()) { sendOrderFailure(...); return; }
}
network.placeOrder(key, amount, ctx.pos(), FulfillmentMode.FULL);      // L337
```

**事実:** 手動経路は `FULL`（全量必須）。自動経路は `PARTIAL`（部分的に届けば可）。
**事実:** どちらも**要求元 = 自分自身のパイプ位置**で注文する。ネットワークに「外部の要求元」という概念は無い。

### 4.3 受け取り

`RequesterModule.route(ctx, item, options)`（L126）は `item.getDestination().equals(ctx.pos())` のとき
`RoutePlan.reroute(requesterDir)`（隣接インベントリ面）を返し、アイテムをチェストへ送る。
配送完了の会計は `PipeRuntime.transferItem`（L458, 下記 §7）が行う。

---

## 5. Supplier の不足判定・注文

**クラス:** `common/src/main/java/com/logistics/pipe/modules/SupplierModule.java`（473 行）

```java
// onTick (L79) → 20 tick ごと checkAndSupply (L171)
Map<ItemStack, Long> currentStock = scanInventory(ctx, supplierDir);
SupplyMode mode = getMode(ctx);                       // BULK50 / INFINITE / PARTIAL / FULL / BULK100 (L57-63)
long pendingAmount = network.getOrderedAmountFor(ctx.pos(), stack);       // L214
long needed = config.amount() - currentAmount - pendingAmount;
SupplierModeConfig modeConfig = SupplierModeConfig.forMode(mode, stack.getMaxStackSize());
long toRequest = requestAmount(modeConfig, target, current, pending,
        () -> availableSpaceProbe - reservedThisCycle,                    // 実インベントリの空きを simulated insert で測定
        () -> network.getAvailableAmount(stack));                         // FULL モード用
if (toRequest > 0) network.placeOrder(ItemStorageLookup.of(stack), toRequest, ctx.pos(), modeConfig.fulfillmentMode()); // L228
```

**事実:** Supplier の「不足判定」は **現物 + 注文中（`getOrderedAmountFor`）** の二重計上で行う。
`requestAmount` は `SupplierModeConfig`（`pipe/network/SupplierModeConfig.java`）に委譲される。
`INFINITE` のみ「空き容量（simulated insert）」基準で、他は目標量基準。
エネルギーはサイクルごとに `RF_PER_DISPATCH_CYCLE = 20`（L68）。

> **推定（Edge 設計への影響）:** Edge 側で「Hub の在庫を見て注文する」場合、`getOrderedAmountFor`
> の意味論（「この位置宛の、まだ届いていない量」）を Hub 側の在庫探索と共用できるなら
> **Supplier / Requester を再実装せずに済む**。ただし `placeOrder` の `requester` 引数は
> ローカル位置であり、Hub 側の会計は別途必要になる。

---

## 6. 自動クラフトの依存関係解決

**クラス:** `common/src/main/java/com/logistics/pipe/modules/CraftingModule.java`（1,188 行）、
`pipe/network/CraftBatchingService.java`（35 行）、`pipe/network/RequestPlanner.java`（128 行）

### 6.1 クラフタ自身の広告

`CraftingModule.updateCrafterSupply(ctx)`（L736-779）:

```java
Map<IItemKey, Long> craftable = new HashMap<>();
craftable.put(ItemStorageLookup.of(resultStack), 0L);                 // available = 0 → オンデマンド製造
network.registerSupply(ctx.pos(), craftable, CRAFTER_PRIORITY);        // L768, priority 5
network.registerCrafterSnapshot(ctx.pos(), snapshot);                  // L773 (バッファ容量)
network.registerProviderCheck(ctx.pos(), (amount, checker) -> checkIngredients(ctx, amount, checker)); // L778
```
`buildCrafterSnapshot`（L711）は `CrafterSnapshot(pos, output, outputCount, ingredients, buffer)` を作る。
`computeBufferState`（L~690）は `CrafterBufferState`（空きバッチ数）を返し、`FULL` の場合は供給を引っ込める。

### 6.2 材料チェックの再帰

```
NetworkController.getMissingIngredients(item, amount)              // L599
 └─ collectMissing(item, amount, claimed, visited)                 // L615
     ├─ 実在庫（available > 0 のプロバイダ）を合算し claimed で差し引く
     ├─ 足りない分は available == 0 のプロバイダ（クラフタ）に委譲
     │   └─ ProviderCanFulfill.getMissing(remaining, checker)      // CraftingModule.checkIngredients
     │       └─ checker.check(ingredient, amount)
     │           └─ (ラムダ, L658) collectMissing(...) 再帰
     ├─ visited でアイテム単位のサイクルガード (L618)
     └─ providerChecks に登録が無い動的プロバイダは「不足」扱い + WARN (L653-656)
```
`claimed` は**共有スクラッチパッド**（L600）で、兄弟ブランチの消費を合成して差し引く。
これが「複数材料が同じ在庫を取り合う」ケースを正しく見積もる仕組み。

### 6.3 実際のクラフト開始（`onDispatch`）

`CraftingModule.onDispatch`（L482）:
1. 結果アイテム・自動クラフタ隣接・個数・バッファを検証。
2. `new CraftBatchingService().safeBatchCount(amount, resultCount, bufferState)`（L517）で**投入可能バッチ数に制限**。
3. 必要性 `ingredientTotals(ctx, batchCount)` を算出。
4. 各材料について「現物 + 注文中 − 既存キューが確保済み」＝フリープールを計算し（L545-600 付近）、
   不足分だけ `network.placeOrder(inputKey, toOrder, ctx.pos())` を**自分宛**に注文（L622）。
5. キューエントリに `requester` / `deliveryId` / `amount` / 材料注文 ID を NBT に保存（L625-635）。
6. 材料が届くと `onTransferToStorage`（L~904）がクラフタへ分配し、`network.notifyDelivery(deliveryId, ...)`（L922）。

**事実:** クラフトの「依存関係解決」は 2 段階。**静的/再帰の見積り**（`getMissingIngredients`）と
**実行段階の材料発注**（`onDispatch` 内の `placeOrder`）が別々に行われる。
ゲートウェイが「中央側の自動クラフトを使う」場合、**この両方を Hub 側で走らせる必要がある**。

`ProcessModule`（`pipe/modules/ProcessModule.java`, 664 行）も同型のオンデマンド製造で、
`PROCESS_PRIORITY` で `available=0` 広告 + `registerProviderCheck` を登録する（L433-436）。
入力の配送先は**サテライト ID**（`findSatellite`, L343）で解決される。

---

## 7. 配送 ID の生成と追跡／完了・失敗の通知

### 7.1 配送 ID（`deliveryId`）＝ 注文 ID（`orderId`）

**事実:** `PipeNetwork.drainDispatch()` L391-392 は `new NetworkCommand.ExtractCommand(cmd.provider(), cmd.requester(), cmd.item(), cmd.amount(), cmd.orderId())` と、
**`DispatchCommand` の orderId をそのまま deliveryId として** `ExtractCommand` に載せる。
`ProviderModule.processDispatchQueue` がそれを `TravelingItem.setDeliveryId(...)`（L331）で物理アイテムに付ける。
→ **配送 ID は「注文 UUID そのもの」**であり、専用の発番系は存在しない。

`ReservationId`（`pipe/network/ReservationId.java`）は別物（予約 ID、UUID ラッパー）で、
注文 ID や配送 ID と混同しないための型（L204 のコメント）。

### 7.2 追跡（in-transit）

`NetworkController.recordDispatched(orderId, shipped)`（L406）→ `reservationManager.transitionByOrder(orderId, IN_TRANSIT)` +
`settleFromQueue(order, shipped)`（L425）で「キューから in-transit へ」移す。
`trackInTransit`（L836）が `inTransitOrders: Map<UUID, Order>` に積む。

### 7.3 完了通知（配送）

`PipeRuntime.transferItem`（L458）が非パイプのターゲットに `storage.insert(...)` して、
**全量入った場合**に:

```java
if (item.getDeliveryId() != null && item.getDestination() != null && inserted == item.getStack().getCount()) {
    PipeNetwork network = NetworkRegistry.getNetwork(world, pos);
    network.notifyDelivery(item.getDeliveryId(), item.getDestination(), ItemStorageLookup.of(item.getStack()), inserted); // L494-501
}
```
→ `PipeNetwork.notifyDelivery(UUID, ...)`（L272）→ 流体パケットでなければ
`controller.notifyDelivery(deliveryId, ...)`（`NetworkController` L515）→ `resolveInTransit(...)`（L549）
→ `releaseInTransit` + `decrementOrdered` + `reservationManager.releaseInFlight` → `jobCoordinator.onDelivery(requester, item, amount)`（`PipeNetwork` L280）。

`resolveInTransit` は **未知の ID・重複 ACK・要求元/アイテム不一致を拒否して WARN**（L552-565）。
これが重複完了通知に対する既存の防御線である。

### 7.4 失敗通知

| 経路 | 場所 | 内容 |
|---|---|---|
| 在庫不足で抽出できず | `ProviderModule.processDispatchQueue` L343-350 | `notifyDeliveryFailed(deliveryId, ...)` → キュー先頭を破棄 |
| インベントリが拒否／ドロップ | `PipeRuntime.dropItem`（L333）, `discardItem`, `notifyDropAndDrop`（L~598） | `notifyDeliveryFailed(L602)` |
| 部分挿入の残り | `PipeRuntime.transferItem` L515-528 | 入った分は `notifyDelivery`、残りは `rehomeRemainder` か失敗 |
| TTL 切れ | `PipeRuntime.routeItem` L285-288 → `expireDelivery` L301 → `Deliveries.abandon` | 注文を戻してアイテムを未経路化 |
| 行き先到達不能 | `NetworkRouterModule.route` L103-111 → `Deliveries.abandon` | 同様 |
| 材料不足で注文自体を取消 | `NetworkController.cancelAndNotify` L813 → `OrderFailureListener` | `jobCoordinator.onOrderFailed` + 近隣プレイヤーへ `broadcastAlert`（`PipeNetwork` L71-83） |

`Deliveries.abandon`（`core/lib/pipe/Deliveries.java` L24）は**注文を戻してから**
`setDestination(null)` / `setDeliveryId(null)` する（コメント L17-22: ID を先に消すと
in-transit 会計・予約・要求元会計が解放されず漏れる）。

`NetworkController.notifyDeliveryFailed(..., amount)`（L529）は失敗量を**新規注文として再投入**し
（L535 `placeOrder(...)`）、`JobCoordinator.onDeliveryFailed`（L180）がジョブの注文インデックスを
差し替える。**再試行はこの経路が担う。**

---

## 8. アイテムのネットワーク投入

投入経路は 3 系統ある（すべてコードで確認）。

| # | 呼び出し元 | メソッド | 用途 |
|---|---|---|---|
| 1 | `ProviderModule.processDispatchQueue` L332 | `ctx.pipeAccess().forceAddItem(traveling, dir)` | 提供者からの抽出（Is 明示的に配送 ID 付き） |
| 2 | `PipeRuntime.transferItem` L~474 | `PipeItemStorage.insertTravelingItem(item)` | パイプ→パイプの受け渡し（メタデータ保持） |
| 3 | `com.logistics.api.LogisticsApi.Registry.transport().tryInsert/forceInsert` | `PipeApi.tryInsert`（`pipe/PipeApi.java` L22-40） | **MOD 間連携の公開 API**。`PipeApi` は `LogisticsPipe` の静的初期化で登録（`LogisticsPipe.java` L81） |

`PipeApi.tryInsert` は `pipeEntity.canAcceptEntireStack(stack, from, false)` を確認してから
`new TravelingItem(stack.copy(), from, LogisticsConfigHost.get(CONFIG.PIPE_MIN_SPEED))` で `addItem`。
**destination / deliveryId なし**＝「未経路のアイテム」なので、`NetworkRouterModule` が
シンク割当 or 注文 claim を行う。

利用例: `automation/fabricator/NeighborItemOutput.java`（L29）、`automation/laserquarry/entity/QuarryOutput.java`（L39）。

**事実:** `TransportApi`（`common/src/main/java/com/logistics/api/TransportApi.java`, 22 行）は
`isTransportBlock` / `tryInsert` / `forceInsert` のみ。**在庫照会・注文・クラフトに相当する
公開 API は存在しない。**

---

## 9. Sink と Default Route の決定

**クラス:** `pipe/network/SinkResolver.java`（235 行, パッケージ private クラス）、
`pipe/modules/SinkModule.java`（316 行）

1. モジュールが `registerSink(pos, priority)` + `registerSinkInterest(pos, Item)`（特定）または
   `registerGenericSinkInterest(pos)`（全般）を呼ぶ。`SinkModule` は 20 tick ごとに再同期する
   （`SinkModule.java`、`NetworkIntegrationGameTestBody` L71 のコメント「SinkModule re-syncs every 20 ticks」）。
2. 解決は `SinkResolver.findSink(stack, filteredOnly, source)`（L177）:
   - 候補集合 = 一般興味 ∪ そのアイテムの特定興味（`candidatesFor`, L190）
   - まず `requireRoom = true` で走査（`worldView.sinkHasRoomFor`, L217）。無ければ `requireRoom = false` で再走査（L186）。
   - プライオリティ降順、同値は `RoutingPreference.among(source, hopDistance)`（L205）。
   - `default route` はプライオリティ 0 の汎用シンク（`SinkModule.setDefaultRoute(ctx, true)`）。
     **既定では OFF**（`NetworkIntegrationGameTestBody` L~150 のコメント）。プレイヤーがレンチ GUI で有効化する。
3. `PipeNetwork.findSinkFor(stack, source)`（L501）は `worldView == null` だと例外を投げる（L502-504）。

**事実:** Sink 解決の優先順位は「一般興味・特定興味 → プライオリティ → 距離」であり、
`NetworkRouterModule.assignDestination`（L129）は**シンク探索 → だめなら注文 claim**（`claimStrayDelivery`）の順で行う。
したがって**「Hub が受け取った未経路アイテム」は通常のシンク／Default Route で普通に物流網へ入る**。
ここにゲートウェイ専用の特別ルールは要らない。

---

## 10. ブロックエンティティの永続化

**クラス:** `pipe/block/entity/PipeBlockEntity.java`（720 行）、基底 `core/lib/block/BaseBlockEntity`

| データ | NBT キー | 書込 | 読込 |
|---|---|---|---|
| 輸送中のアイテム | `ItemsInTransit`（`TravelingItem.CODEC`） | `saveLogisticsData` L229-247 | `loadLogisticsData` L274-300 |
| モジュール状態 | `ModuleState`（`CompoundTag`） | L246 | L292-300 |
| 接続種別（クライアント描画用） | `ConnectionTypes` | L249-258 | L303-312 |
| パワーアームマスク | `PoweredArmMask` | L261-263 | L315 |
| エネルギー | `Energy` | L266-268 | L318-320 |

モジュールは `ctx.moduleState(this)`（`PipeContext` 経由 → `PipeBlockEntity.getOrCreateModuleState`, L428）に
**自分の名前空間の CompoundTag** を書く。`ProviderModule` の `dispatch_queue` がその実例。
`ctx.getInt/saveInt/getCompoundTag/putCompoundTag/markDirtyAndSync` が API（`core/lib/pipe/PipeContext.java`）。

**事実:** モジュール状態は `PipeContext` を通してのみ触れる。**モジュールは block entity を直接知らない**
（`ProviderModule` は `onWrench` で `(PipeBlockEntity) ctx.blockEntity()` にキャストしているが L522、例外的）。

**事実:** パイプ破壊時は `PipeBlock.onRemove` → `PipeBlockEntity.onPipeRemoved(pos)`（L381）が
`travelingItems` をドロップ → `dropChassisModules` → `NetworkRegistry.removePipe(level, pos)`（L389）を行う。
`setRemoved()`（L369）はコメント通り**チャンクロード解除でも呼ばれる**ため、破棄処理はここに置かない（L370-372）。

---

## 11. チャンクのロード・アンロード

**事実:**
- `NetworkRegistry` は `Level` をキーにした静的マップで、**チャンク境界を一切知らない**。
- `checkNetworkSplit` の `requestReregistration`（L509-519）は「**未ロードのパイプは nudge しない**」
  （`if (!level.hasChunkAt(pos)) continue;` L512）。コメント: 「Unloaded pipes need no nudge: the mask is not persisted, so they re-fire on load.」
- `NetworkRegistry.clearLevel(Level)` は `LevelEvent.Unload` で呼ばれる（NeoForge `NeoForgeNetworkTickHandler.onLevelUnload` L25-30）。
- **Fabric 側は `FabricServerLevelEvents.register()`（L13-15）が `CableNetworkManager.clearLevel` のみ呼び、
  `NetworkRegistry.clearLevel` を呼んでいない。**（NeoForge との非対称。1.21.1 の事実）

> **推定:** Fabric ではサーバ再起動・レベル再読込時に `NetworkRegistry` の静的マップが前の `Level`
> インスタンスを掴んだまま残る可能性がある。ただし `Level` の equals/hashCode は同一性ベースなので
> 古いエントリは到達不能になり、実害はメモリリーク程度に留まる見込み。ゲートウェイ実装では依存しない。

**チャンクローダーの使用:** 物流パイプ側には `forceLoad` 相当の呼び出しが無い
（`grep -rln 'forceLoad\|ChunkEvent'` の結果は `MachineBuilder`, `LaserQuarryBlockEntity`,
`QuarryGameTestBody`, `NeoForgeNetworkTickHandler` のみ）。要求仕様の「独自チャンクローダーを作らない」は
既存実装と整合する。

---

## 12. MOD 間連携用の公開 API（1.21.1 の現状）

| 公開面 | パス | 内容 | 既存の利用者 |
|---|---|---|---|
| `LogisticsApi` / `TransportApi` | `common/src/main/java/com/logistics/api/` | パイプへのアイテム投入 3 メソッド。`Registry.transport(api)` で後から差し替え可 | `LogisticsPipe` L81（登録）、Fabricator / Quarry（利用） |
| `PipeApi` | `common/src/main/java/com/logistics/pipe/PipeApi.java` | `TransportApi` の実装 | `LogisticsPipe` |
| `PlatformService` / `ServerNetworking` | `core/lib/platform/` | ローダー抽象（設定ディレクトリ、流体単位、パケット送信） | 各ローダーの SPI 実装 |
| `DomainBootstrap` | `core/bootstrap/` | `ServiceLoader` によるドメイン登録 | `LogisticsCommonBootstrap` |

**事実:** 在庫照会・注文・クラフト予約に相当する**公開 API は無い**。
外部 MOD が物流ネットワークに注文する唯一の公開手段は「`RequesterModule` を載せたパイプを隣接させ、
`RequesterModule.requestItem(...)` を呼ぶ」だが、これは `pipe.modules` の内部クラスであり、
`PipeModuleHelper`（`pipe/ui/PipeModuleHelper.java`）と `PipeBlockEntity` に依存する。

**事実:** `core.lib.network.*`（`ILogisticsNetwork` 等）は `common` 内の**内部契約**であり、
ABI の安定性を約束する記述は見当たらない（`docs/agents/architecture.md` では
「`core.lib` は contract layer」と書かれているが、`api` とは区別されている:
「`com.logistics.api`（`LogisticsApi`, `TransportApi`）は public API surface」）。

---

## 13. モジュール機構（ゲートウェイを「パイプ＋モジュール」として作る場合の土台）

- `Module`（`core/lib/pipe/Module.java`）は既定実装付きの多数のフックを持つ（`onTick` は
  `@Deprecated` で `TickingModule` を使う、`route`, `getPipeArm`, `onWrench`, `appendHud`, `getMaxSpeed` 等）。
- ロール抽出: `TickingModule`, `RoutingModule`, `DispatchableModule`（`onDispatch`, L27）,
  `TransferHandlerModule`, `ItemAcceptingModule` など。
- `PipeContext`（`core/lib/pipe/PipeContext.java`）が `world()`, `pos()`, `network()`, `pipeAccess()`,
  `getInventoryConnections()`, `moduleState()`, `consumeEnergy()` を提供。
  `network()` は `NetworkRegistry.getOrCreateNetwork` に委譲（`PipeBlockEntity.getNetwork`, L480-484）。
- モジュールの付与は `PipeTypes`（パイプ種別ごとの固定構成）**または** `ModuleItem`（チェーンシスへ装着,
  `LogisticsPipe.ITEM.*_MODULE` L437 以降）。チェーンシスの `ModuleState` はアイテムに保存され、
  ブロック設置時に戻る（`PipeBlockEntity.applyModuleStateToStack`, L419）。

**事実:** モジュールは**アイテム登録が必要**（`LogisticsPipe.ITEM` の `INSTANCE.registerItem(...)`）。
新規モジュールを「アイテムとして」提供するには `LogisticsPipe` のアイテム表を変更する必要がある。

---

## 14. 「1 対 1 の Hub/Edge」に既存実装が合わない点（事実としての制約）

P2 調査で明確になった、**上流コードが前提としている同一ネットワーク前提**:

1. **注文の宛先は BlockPos のみ。** `Order` は `requester: BlockPos`（`Order.java` L12）、
   `ItemRequest` は `destination: BlockPos`（`ItemRequest.java` L14）。**レベル（次元）も
   ネットワーク ID も持たない。** したがって「別次元の同じ座標」を区別できない。
2. **目的地への経路解決はローカルグラフ限定。** `NetworkRouterModule.route` は
   `network.getNextHop(ctx.pos(), item.getDestination())`（L94）で次ホップを決め、
   失敗時は `Deliveries.abandon` → 再割当か `RoutePlan.drop()`（L103-112）。
3. **配送通知は「到着したネットワーク」に返す。** `PipeRuntime.transferItem` は
   `NetworkRegistry.getNetwork(world, pos)`（L494）で**今アイテムがいる**ネットワークを取り、
   その `notifyDelivery(deliveryId, destination, ...)` を呼ぶ。`deliveryId` は Hub 側の注文 ID。
4. **ネットワークは Level 単位の静的マップ**（`NetworkRegistry` L32-33）。次元をまたぐグラフは存在しない。
5. **ネットワーク ID は永続化されない**（§2.2）。再起動で新しい UUID になる。
6. **`claimStrayDelivery` は同一グラフ内でルーティング可能な要求元のみ**候補にする
   （`PipeNetwork.claimStrayDelivery` L247-250 の `routable` 述語）。
7. **サテライト登録は論理 ID → BlockPos**（`NetworkRegistry` 相当の `PipeNetwork.satellites`,
   L46）で、こちらも Level を運ばない。ただし `ProcessModule` は「同一ネットワーク内の別位置」への
   配送先指定にのみ使う。

> **結論（推定）:** 「Hub と Edge の NetworkGraph を完全統合しない」「Edge 間を直接ルーティングしない」
> という要求は、**上流の設計と正面から衝突するのではなく、むしろ上流の前提に沿う**。
> 上流は元々「単一 Level・単一グラフ」を前提にしており、**跨いだ瞬間に経路と通知の意味論が崩れる**。
> したがってゲートウェイ側で明示的な境界（Gateway ブロック = グラフの終端）を設けるのが整合的である。

---

## 15. 調査で確認した「事実」と「推定」のまとめ

**コードで確認した事実（再掲・重要度順）**
1. `deliveryId` は `orderId` そのもの（`PipeNetwork` L391-392）。
2. 注文・予約・in-transit 会計はメモリのみ（`NetworkController` に NBT 無し）。提供者キューは NBT。
3. オンデマンド製造は `available = 0` の供給エントリ + `ProviderCanFulfill` で表現（`CraftingModule` L768/778）。
4. 材料チェックは再帰 + 共有 `claimed` + `visited` サイクルガード（`NetworkController.collectMissing` L615-671）。
5. 未経路アイテムは「シンク → 注文 claim → ドロップ」の順で処分（`NetworkRouterModule` L129-151）。
6. ネットワーク分割で隣接ブロックには `NetworkTopologyListener` が通知される（`NetworkRegistry` L522-530）。
7. `PipeBlockEntity.setRemoved()` はチャンクアンロードでも呼ばれる；破棄処理は `onPipeRemoved`（L381）。
8. 物流パイプはチャンクローダーを使っていない。
9. 公開 API はアイテム投入 (`TransportApi`) のみ。
10. Fabric 側は `NetworkRegistry.clearLevel` を呼んでいない（NeoForge との非対称）。

**推定（コードから導出、実機未検証）**
- A. 別次元の座標衝突は `BlockPos` のみの設計では区別できない → Hub/Edge はペアリング ID で明示化が必要。
- B. `NetworkTopologyListener` 未実装のゲートウェイは分割後に古いネットワークを掴み得る。
- C. Fabric の `clearLevel` 非呼び出しはメモリリーク程度で実害は小さい見込み（未検証）。
- D. Sized な跨ぎ配送では、Hub 側 in-transit 会計を「Gateway 到着」を以て完了にすれば、
  上流 `resolveInTransit` の検証（要求元/アイテム一致）をそのまま満たせる。

---

## 16. 次ドキュメントへの引き継ぎ

- 実装方式の比較 → `implementation-options.md`
- 具体的な設計（ペアリング、バッファ、注文対応表、切断/再起動/破壊時処理） → `proposed-design.md`
- 検証手段 → `test-plan.md`
- 段取りと侵襲度 → `implementation-roadmap.md`
