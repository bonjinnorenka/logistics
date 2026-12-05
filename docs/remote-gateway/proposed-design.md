# Remote Gateway — 設計案（`mc/1.21.1`, 推奨方式 C）

本書は `implementation-options.md` で推奨した **案 C（Fork 内に直接実装、上流は登録のみ）** を前提に、
`architecture-analysis.md` で確認した事実に基づいて Gateway の設計を具体化する。

各節は次の形で書く。

- **事実** — 1.21.1 のソースで確認したこと（ファイル:行）
- **設計** — その事実に載せる方針
- **リスク / 未解決** — 実装時に確認すべき点（推定を含む）

---

## 0. 設計の基本原則

1. **Gateway はグラフの終端である。** `INetworkGraph` / `NetworkGraph` / `NetworkRegistry` を
   一切変更しない（`architecture-analysis.md` §14 の「同一 Level・同一グラフ前提」を尊重）。
2. **既存経路を再利用する。** 在庫公開は `ILogisticsNetwork.registerSupply`/`getAllAvailableItems`、
   注文は `placeOrder`、クラフトは既存 `CraftingModule` にそのまま走らせる。
3. **防止すべきは新規機能由来の増殖・消失・無限循環のみ。** 分散トランザクション（2 相コミット等）は作らない。
4. **上流の会計を二重化しない。** Hub 側の注文は Hub ネットワークの `NetworkController` が持つ。
   Gateway は「その注文を誰が待っているか」だけを自前の表で持つ。

---

## 1. 配置とトポロジ

```
[ Hub 次元 ]                                    [ Edge 次元 ]
 倉庫 ── Provider ─┐                             ┌── Requester ── 倉庫
                   ├── 物流パイプ網 ── HubGateway══╡══EdgeGateway ── 物流パイプ網
 自動クラフタ ─────┘                             └── Supplier ─── 機械
                   (Hub ネットワーク A)                       (Edge ネットワーク B)
```

- **Hub Gateway / Edge Gateway は「隣接パイプとだけ接続するブロック」**。
  パイプではないので `NetworkRegistry` のグラフには入らない。
  隣接するパイプ（1 本以上）の `ILogisticsNetwork` を **毎 tick 解決し直す**。
- Hub Gateway と Edge Gateway の対応は **ペア ID（文字列または UUID）** で表現する（1 対 1）。
- 1 つの Hub ネットワークに複数の Hub Gateway を置けるようにする（要求仕様）。
  各 Hub Gateway は別々のペア ID で独立して動く。

**事実:** パイプでないブロックも `PipeConnection` の `INVENTORY` / `PIPE` 種別でパイプと接続できる
（`core/lib/block/capability/PipeConnection.java`、`PipeBlock.getConnectionType`）。
Hub/Edge Gateway はパイプから見て **インベントリ面**として接続させ、`IItemStorage` を公開する。

> **既存の先行例（コードで確認）:** `PowerJunctionBlockEntity`
> （`common/src/main/java/com/logistics/pipe/block/entity/PowerJunctionBlockEntity.java`）が
> **まさにこのパターンの先例**である。
>
> - `extends MachineEntity implements PipeConnection, NetworkTopologyListener, NetworkEnergySupplier`（L32-33）
> - `getConnectionType(Direction)` が常に `PipeConnection.Type.POWER` を返す（L121-123）ことで、
>   隣接パイプが接続アームを描画し、動力源として認識する
> - `onNetworkTopologyChanged()`（L113-115）で自分のキャッシュを無効化する
> - `setRemoved()`（L100-108）でネットワークへの登録を解除する
>
> **Gateway はこの構造をそのまま踏襲する。** 異なるのは `getConnectionType` が返す種別
> （Gateway は `INVENTORY` 相当）と、`IItemStorage` を公開する点だけである。これにより
> 「非パイプのブロックをパイプ網の端に置く」ための配線（`PipeConnectionLookup`, `PipeBlock.getConnectionType` L429）を
> 再発明しなくて済む。

> **設計判断:** Gateway を「パイプ＋モジュール」ではなく「独立ブロック＋`IItemStorage`」にする理由は、
> (a) グラフに入れない、(b) `PipeBlockEntity` の内部（`TravelingItem`, `moduleState`）に依存しない、
> (c) 破壊時のアイテム処理を `onRemove` で完全に制御できる、の 3 点。

---

## 2. ペアリング

### 事実

- `NetworkRegistry` は `Level` キーの静的マップ（`NetworkRegistry.java` L32-33）。次元を跨ぐ概念が無い。
- ネットワーク ID は永続化されない。サーバ再起動で `UUID.randomUUID()` から作り直される。
- `BlockPos` に次元情報は無い（`Order.requester` は `BlockPos` のみ, `Order.java` L12）。

### 設計

```
GatewayPairKey = (pairId: String, role: HUB | EDGE)
```

- プレイヤーは Hub Gateway と Edge Gateway の GUI で **同じ `pairId` を入力**してペアリングする
  （または Hub から発行した短いコードを Edge に入力する）。
- `GatewayPairRegistry`（サーバ、`Map<String, Entry>`）が `pairId → (dimension, BlockPos, role)` を解決する。
  サーバ再起動時は `ServerStartedEvent`（＝最初の tick）で**ロード済みの Gateway BlockEntity が
  自分を再登録する**だけ。ディスク上の索引は持たない（`NetworkRegistry` と同じ「遅延再構築」）。
- `pairId` はマルチプレイのサーバ管理者が衝突を避けられる程度の一意性でよい。
  自動生成時は `UUID.randomUUID().toString().substring(0,8)`。

**検証（不正ペアの拒否）**
- 同じ `pairId` に HUB が 2 つ、または EDGE が 2 つ → 後勝ちにせず**両方リンク切断**（曖昧なまま動かさない）。
- ペアリング時と毎 tick で **`role` が HUB/EDGE で対応しているか**を確認。
- **同一 `Level` 内の自己ペアリング**（Hub と Edge が同じ次元・同じ座標）を拒否。

> **事実との対応:** 上流の `PipeNetwork.satellites`（`PipeNetwork.java` L46）も「論理 ID → BlockPos」の
> 同型の仕組みで、Level を運ばない。Gateway はこれに **Level/次元を足したもの**と理解できる。

---

## 3. 在庫情報の公開とキャッシュ

### 事実

- `ILogisticsNetwork.getAllAvailableItems()` は `Map<ItemStack, Long>` を返す（L53）。
  `NetworkController.getAllAvailableItems()`（L757-767）は **いずれかの供給点で `available > 0` の合算**で、
  クラフタ（`available == 0`）は 0 を足すだけ。
- `getAvailableAmount(ItemStack)`（L46）は、クラフタが 1 つでもあれば `Long.MAX_VALUE` を返す（L743-752）。
- 供給表は各プロバイダの「6 tick ごとの全量貼り直し」で更新される（`ProviderModule` L240, L541）。

### 設計

**Hub 側の在庫スナップショット（`HubStockCache`）**

| フィールド | 更新方法 |
|---|---|
| `Map<IItemKey, Long> stock` | 20 tick ごとに `network.getAllAvailableItems()` から `available > 0` のみを取り出す |
| `Set<IItemKey> craftable` | 20 tick ごとに、`stock` に無いアイテムのうち `network.getAvailableAmount(stack) == Long.MAX_VALUE` のものを候補にする |
| `long capturedAt`（gameTime） | スナップショット取得時刻 |
| `long generation`（自増） | スナップショット世代。Edge への転送に載せる |

**設計上の制約（重要）:** `getAllAvailableItems` はクラフタを 0 として混ぜるため、
「クラフト可能」の列挙は `getAllAvailableItems` だけではできない（`implementation-options.md` B7）。
現実的な近似は次の 2 段階:

1. Edge が検索したアイテム `x` について、Hub が `getAvailableAmount(x)` を都度呼ぶ
   （`Long.MAX_VALUE` なら「オンデマンド製造可」）。
2. 在庫の一覧表示は `getAllAvailableItems()` のスナップショットを返す（クラフト専用アイテムは
   一覧に出ないが、**検索すれば出る**）。

これは要求仕様の「在庫検索ができる」「自動クラフトを利用できる」を満たす最小構成である。
より良い列挙（クラフタの出力一覧）は後述の「拡張点」で扱う。

**キャッシュの粒度と鮮度**
- キャッシュ TTL: 20 tick。ただし Hub 側で注文を出した直後は **無効化**する
  （`getOrderedAmountFor` の増加をすぐ Edge に反映するため）。
- スナップショットは **`generation` 付きで Edge に転送**し、Edge は世代が古い応答を捨てる。
- 転送量: アイテム 1 件あたり ~40 byte。1,000 種でも ~40 KB。**プロトコルは 1 回のフル
  スナップショットで十分**（差分転送は作らない）。

---

## 4. 既存 Provider / Requester の再利用可能性

### 事実

| モジュール | 再利用できる部分 | できない部分 |
|---|---|---|
| `ProviderModule` | Hub 側で「Gateway の中身を在庫として広告する」なら、`IItemStorage` を実装した `RemoteInventoryView` を隣接させ、`ProviderModule` を**そのまま**載せられる | クラフタの列挙（§3）はできない |
| `RequesterModule` | Edge 側で「Gateway の中身を在庫として要求する」なら、`RequesterModule` を**そのまま**載せられる（`getAvailableAmount`/`placeOrder` が Edge の `ILogisticsNetwork` で解決される） | `placeOrder` の `requester` は**Edge 側の BlockPos**。Hub 側の配送は Hub Gateway が受け取るので、Requester の `getOrderedAmountFor` と Gateway の在庫ビューが一致しない |
| `SupplierModule` | 同上（不足判定に `getOrderedAmountFor` を使う, L214） | 目標量の維持は Edge 内の在庫のみを見る。Hub からの到着分は Web の在庫に反映されるので、`RemoteInventoryView` が「Hub から来た分」を減らせば成立する |
| `CraftingModule` | Hub 側のクラフタへ `placeOrder` すれば**既存コードがそのまま動く**（材料発注・バッチ制限・キュー永続化すべて） | クラフト完了の通知を Hub Gateway が受け取る手段が無い（§6 で扱う） |

### 設計（透過利用の可否）

**結論（推定を含む）:** 「Requester/Supplier から透過的に使える」は**完全には実現しない**。
理由は、要求元の会計が `Order.requester = BlockPos`（Edge 側のパイプ）で閉じており、
Hub ネットワークの供給は Edge ネットワークの `NetworkController` から見えないため、
`getOrderedAmountFor` と `getAvailableAmount` の意味が **2 つのネットワークに分かれて**しまうから。

**取る方針:**
- **Phase 1（最小）:** 専用の `EdgeGatewayBlockEntity` に在庫検索 GUI と注文入力を実装する。
  `Requester`/`Supplier` の透過利用は**しない**。要求仕様の「可能なら」に該当。
- **Phase 2（透過）:** `RemoteInventoryView` を `IItemStorage` として Edge パイプに隣接させ、
  `RequesterModule` をそのまま載せる。`getAvailableAmount` 相当は
  「Hub の在庫 − 注文中」を `RemoteInventoryView` の `simulateExtract` で表現する。
  このとき `getOrderedAmountFor` の二重会計を **Gateway 側の `RemoteOrderTable` で吸収**する。
  ただし `RequesterModule` のコード（`getOrderedAmountFor` と `placeOrder` の組み合わせ）は
  変更しないので、**在庫ビューが「注文済み分」を差し引いて見せる**のが唯一の整合点になる。

---

## 5. 自動クラフト注文の委譲

### 事実

- クラフタは `registerSupply(pos, {output → 0}, 5)` + `registerProviderCheck`（`CraftingModule` L768/778）。
- `NetworkController.tryDispatchFrom`（L342-351）は `available == 0` の供給点に対し
  `getMissingIngredients(item, amount)` で材料チェーンを検証し、`DispatchCommand` を出して
  `CraftingModule.onDispatch` を呼ぶ（`MinecraftWorldView.dispatch` L111-118）。
- 材料は `onDispatch` 内で **クラフタ自身宛に** `placeOrder` される（`CraftingModule` L622）。
- 出力は `onExternalInsert` / `onTransferToStorage` 経由で requester に送られる。

### 設計

Hub Gateway は **クラフト専用 API を作らない**。

1. Edge から `craft(x, n)` を受ける。
2. Hub は `network.getAvailableAmount(x)` が `Long.MAX_VALUE`（クラフタあり）かつ
   `network.getMissingIngredients(x, n)` が空であることを確認する。
3. `network.placeOrder(x, n, hubGatewayPos, FulfillmentMode.FULL)` を発行する。
   `requester = HubGateway の隣接パイプ位置`（Gateway がインベントリとして見える位置）を指定する。
4. 既存の `CraftingModule` が材料を集め、クラフトし、`requester` へ配送する。
   Hub Gateway はその到着を隣接インベントリ受け取りで観測する。
5. `getOrderedAmountFor(hubPos, x)` が 0 になった時点で「Hub 側ネットワークとしては完了」。

**事実との対応:** `placeOrder` の `requester` は「配送先のパイプ位置」である
（`ExtractCommand` の `requester` が `TravelingItem.setDestination` に入る, `NetworkRouterModule` L92）。
Gateway はパイプではないので、**隣接パイプの位置**を requester にする必要がある。
これは `RequesterModule` が `ctx.pos()`（自分自身のパイプ位置）で注文しているのと同じセマンティクス。

> **未解決（実装前に確認）:** `TravelingItem` の destination が Gateway 隣接パイプの位置で、
> そのパイプに `SinkModule` も `RequesterModule` も無い場合、`transferItem` で
> 「パイプ→非パイプ（Gateway）」へ渡る経路になるか。`PipeRuntime.transferItem`（L458）は
> `ItemStorageLookup.find(world, targetPos, direction.getOpposite())` で Gateway の `IItemStorage` を見つけ、
> `storage.insert(...)` する（L~490）。したがって **Gateway が `IItemStorage` を公開すれば到着する**。
> ただし destination に到達した時点で `notifyDelivery` は **Gateway が挿入したかどうかに関わらず**
> `inserted == 全量` の条件で呼ばれる（L494-501）。この挙動は実験で確認する（`test-plan.md` TG-1）。

---

## 6. 転送バッファ

### 事実

- `TravelingItem` は `CODEC` で NBT 化できる（`PipeBlockEntity.saveLogisticsData` L229-247）。
- `ProviderModule` は NBT に `dispatch_queue`（要求元・配送 ID・アイテム・量）を持つ（L455-498）。
- 転送中のアイテムは `PipeBlockEntity` の `ItemsInTransit` に永続化される（L231-245）。

### 設計

Gateway ごとに **有界な転送バッファ**を持つ。各要素は:

```
TransferEntry {
    UUID localId;         // Gateway 内で一意
    ItemStack stack;      // ItemStack.CODEC でシリアライズ
    long amount;          // stack.count と独立（大きな注文の断片）
    UUID remoteOrderId;   // 相手側の注文 ID（Hub の orderId または Edge の orderId）
    long deadlineTick;    // gameTime ベースの失効
    State state;          // QUEUED → IN_FLIGHT → (ARRIVED | LOST)
}
```

- **上限**: 件数（例 64）と合計アイテム数（例 65,536）。上限に達したら `onDispatch` で
  **受け取らない**（`return -1` の deferred は使えないので `0` を返し、上位が `markSupplyUnavailable` する）。
- **進行**: Hub → Edge は「Edge が poll したら次を渡す」**pull モデル**にする。
  Edge 側の受入能力（インベントリ空き）がバックプレッシャーになる。
  push モデルにすると、Edge のインベントリ満杯時に Hub が抱え続けることになる。
- **永続化**: `TransferEntry` は Gateway の BlockEntity NBT に保存（`ItemsInTransit` と同じ方式）。

**事実との対応:** 上流の `ProviderDispatchQueue` は「約束を返してから 6 tick ごとに少しずつ取り出す」
非同期モデル（`ProviderModule` L255-263, L293）。Gateway の転送バッファはこの考え方を踏襲しつつ、
**キューは必ず永続化する**（上流の注文会計は永続化されないが、物理アイテムを持つ側は永続化する）。

---

## 7. 注文 ID の対応付け

### 事実

- `deliveryId` は `orderId` そのもの（`PipeNetwork.drainDispatch` L391-392）。
- `NetworkController.resolveInTransit`（L549-580）は、未知の ID・重複 ACK・要求元/アイテム不一致を拒否する。
- `notifyDeliveryFailed(orderId, ...)` は失敗きた分を**新しい注文として再投入**する（L529-536）。
  すなわち **失敗しても orderId は変わる**（`placeOrder` が新 UUID を振る, L183）。

### 設計

**2 つの ID を分けて持つ（混同しない）。**

| ID | 発行主体 | 寿命 | 使途 |
|---|---|---|---|
| `remoteOrderId` | 要求を開始した Gateway（Edge なら Edge が発行） | 要求の開始から最終状態まで | 上位（Requester/Supplier）↔ Gateway の対応 |
| `hubOrderId` | Hub ネットワークの `NetworkController.placeOrder` | 1 回の dispatch 試行 | `notifyDelivery*` / 再投入の単位 |

`RemoteOrderTable`（Gateway の BlockEntity 内）:

```
edgeOrderId → RemoteOrder { hubOrderId, item, requested, delivered, state, updatedAt }
```

- `hubOrderId` が変わった場合（`notifyDeliveryFailed` による再投入）、**`RemoteOrder.hubOrderId` を
  更新する**。更新のきっかけは `getOrderedAmountFor(hubPos, item)` の減少＋再増加ではなく、
  **Hub Gateway 自身が配送失敗を観測した時点**（§8）で `hubOrderId` を置き換える。
- 注意: 上流は再投入の新 orderId を**呼び出し側に返す**（`notifyDeliveryFailed` の戻り値 `UUID`）。
  しかし Gateway は `notifyDeliveryFailed` を **呼ぶ側ではない**ので、戻り値を受け取れない。
  代わりに「`getOrderedAmountFor` でHub 側の未達量を見る」しかない（§8）。

> **設計上の妥協:** `remoteOrderId → hubOrderId` の 1 対 1 対応は、再投入で `hubOrderId` が
> 変わるたびに追随する必要がある。完全な追随ができない場合は **`remoteOrderId` をキーにして
> 「アイテムと数量」だけで再照合**する（`RemoteOrderTable` は `(item, amount)` のキューを持ち、
> Hub 側の未達合計と突き合わせる）。これは上流の `Order` がアイテム+量しか持たないことに対応する。

---

## 8. 重複注文の防止

### 事実

- `RequesterModule.processRequests`（L171）は `network.getOrderedAmountFor(ctx.pos(), stack)` で
  「注文済みで未達」を引いて差分だけ注文する。
- `SupplierModule.checkAndSupply`（L214）は現物 + pending で同じことをする。
- `NetworkController.placeOrder`（L181）は重複排除を**しない**（呼び出し側の責務）。
- 上流の `claimStrayDelivery` は「迷子」を注文に割り当てる（L461）が、二重配送は防がない。

### 設計

**Edge 側の重複防止（Gateway 内）**
1. `RemoteOrderTable` に「同じ `(item, amount)` の `QUEUED | IN_FLIGHT` が既にある」なら**新規発行しない**。
   返答は `ALREADY_ORDERED`（残数と `remoteOrderId` を返す）。
2. 定期処理（20 tick）で、`HubStockCache` の在庫が十分かつ未達注文が無い場合のみ新規注文を出す
   （`RequesterModule` の「1 サイクル 1 件」と同じ抑制）。

**Hub 側の重複防止（Gateway 内）**
1. Hub ネットワークに対する `placeOrder` は、`getOrderedAmountFor(hubPos, item)` で
   「すでに注文中の量」を確認したうえで行う。
2. 同じ Edge ペアから同じアイテムの注文が連続する場合、**前の注文の未達量を差し引いて**出す。
3. `hubOrderId` は Gateway の NBT に保存する。再起動時に「Hub 側に存在しない `hubOrderId`」は
   **失効扱い**にして `TransferBuffer` の対応エントリを `LOST` へ遷移させ、アイテムは破棄せず
   Hub 側の在庫に戻す（§11）。

**無限循環の防止**
- Gateway は Gateway を中継しない（ポート／面の制限）。Hub Gateway のインベントリ面と
  Edge Gateway のインベントリ面が直接接続しないよう、**Gateway は他の Gateway を隣接パイプとして
  認識しない**（`pipe/remote` 内で「隣接は `PipeBlock` のみ」を条件にする）。
- `RequesterModule` による「Hub の在庫を見て注文 → Hub が Edge へ送る → Edge で Requester が
  また Hub の在庫を見て注文」は、要求仕様の
  「Hub から Edge への未注文アイテムの配送」を禁止することで断つ。
  実装上は **Edge 側の `RemoteInventoryView` を Requester の供給源にしない**（Phase 1）。
  Phase 2 で透過利用する場合も、**Edge の `RemoteInventoryView` は「Hub へ送る方向」にのみ見せ、
  Hub からの到着分を在庫として数え直さない**（到着分は Edge の倉庫に入るので、Requester の
  目標量計算には含まれる。ここが唯一の循環候補なので、テストで明示的に捕捉する）。

---

## 9. 受入可能数量とバックプレッシャー

### 設計

| 段 | 受け入れ判断 |
|---|---|
| Edge → Hub（吸い上げ要求） | Edge は `TransferBuffer` の空き（件数・合計数）に応じて **1 tick あたり最大 1 エントリ** 送る |
| Hub → Edge（配送要求） | Hub は Edge の `TransferBuffer.advertisedCapacity()`（Edge が定期的に送る残容量）を超えて送らない |
| Hub の物理受け取り | Hub Gateway の `IItemStorage.insert` は**空きがある分だけ**受け取り、残りを返す（`insert` は部分挿入を許す契約） |

**事実:** `ProviderModule.extractFromNeighbors`（L394）は `IItemStorage.insert(...)` の戻り値を
「実際に入った量」として扱い、部分挿入を許容する（`refundExtraction` L417-434）。
`PipeRuntime.transferItem` も `inserted < count` のとき残りを `rehomeRemainder` かドロップにする（L515-528）。
したがって Gateway の `insert` が**全量受け入れない場合でも上流は壊れない**が、
残りは上流の「再ホーム or ドロップ」に行く（＝アイテムは失われないが Gateway に来ない）。
バックプレッシャーとして「受け入れません」を正しく伝えるには、**部分挿入ではなく
「容量に余裕が無いときは 0 を返す」**方が上流の再ホームを誘発しやすい。

> **リスク:** `sinkHasRoomFor`（`IWorldView` L48）は `true` を既定で返す。Gateway が
> `IItemStorage` を公開する場合、`hasRoom` 相当の判定は `ItemStorageLookup` 側の実装に依存する。
> ここは実機で確認する（`test-plan.md` TG-2）。

---

## 10. 転送途中の接続切断・チャンクアンロード・サーバ再起動

### 事実

- `PipeBlockEntity.onPipeRemoved`（L381）は **破壊時のみ**呼ばれ、`setRemoved()`（L369）は
  チャンクローダー解除でも呼ばれる（コメント L370-372）。
- `NetworkRegistry.clearLevel`（L563）は `LevelEvent.Unload` で呼ばれる（NeoForge のみ）。
- 上流の注文会計（`NetworkController`）はメモリのみ。提供者のキューは NBT 永続。
- `PipeRuntime` は TTL 切れで `Deliveries.abandon` する（L285-301）。

### 設計

| イベント | Hub Gateway | Edge Gateway |
|---|---|---|
| **チャンクローダー解除**（`BlockEntity#setRemoved`） | 何もしない（状態は NBT に残る） | 同左 |
| **ブロック破壊**（`onRemove`） | `TransferBuffer` の全エントリを**アイテムとしてドロップ**（`PipeBlockEntity.dropItem` L351 と同型）。`RemoteOrderTable` は破棄 | 同左。**Hub 側に「Edge が消えた」を通知する必要はない**（Hub が感知できないから。§11） |
| **次元アンロード**（`LevelEvent.Unload` / `ServerLevel` の unload） | 状態は NBT にあるので何もしない。`GatewayPairRegistry` から自ペアを外す | 同左 |
| **サーバ停止**（`ServerStoppingEvent`） | `saveAdditional` に全状態を書く | 同左 |
| **サーバ再起動** | ロード時に NBT から復元。**`hubOrderId` は Hub 側ネットワーク再構築後に存在しない**ため、全部 `LOST` → 在庫に戻す（§11） | ロード時に `remoteOrderId` と `TransferBuffer` を復元。Hub 側の在庫は再問い合わせ |

**「切断」の意味論:** Hub と Edge は別ネットワークなので、**上流の TTL（`TravelingItem.isExpired()`）は
Gateway を跨いだ瞬間に意味を失う**。Gateway 内の `TransferEntry.deadlineTick` が
Gateway 区間の TTL になる。デフォルトは 600 tick（30 秒）とし、超えたものは `LOST` にして
**アイテムをドロップし、Hub 側の注文をキャンセルする**（`network.cancelOrder(hubOrderId)`）。

---

## 11. Gateway 破壊時のアイテム処理

### 事実

- `PipeBlockEntity.dropItem(Level, BlockPos, TravelingItem)`（L351）は
  `new ItemEntity(world, center, stack.copy())` + `setDefaultPickUpDelay()`。
- `ProviderModule.dropAtPipe`（L437-451）は同じ方法で「回収不能なアイテムを床に落とす」。
- 上流は「アイテムを消さない」を一貫して守っている（`refundExtraction`, `rehomeRemainder`, `dropItem`）。

### 設計（アイテム消失ゼロを優先）

**Hub Gateway 破壊時:**
1. `TransferBuffer` の全エントリを保存済みの `ItemStack` に戻して**床にドロップ**。
2. `RemoteOrderTable` の `IN_FLIGHT` 注文を `network.cancelOrder(hubOrderId)` で取り消す。
   ただし、すでに Hub のパイプ網に入っている分（provider の `dispatch_queue` / `TravelingItem`）は
   上流の責務で、そのまま流れる。**Gateway に来なかった分は Hub のデフォルトルートに落ちる**（許容）。
3. `GatewayPairRegistry` から自ペアを除去。

**Edge Gateway 破壊時:**
1. 同じく `TransferBuffer` をドロップ。
2. **Hub 側の未達注文は取り消せない**（Hub は Edge の存在を知らないため）。
   → Hub Gateway は「`remoteOrderId` の宛先に一定時間（例: 200 tick）応答が無い」場合に
   `cancelOrder(hubOrderId)` し、`TransferBuffer` の該当エントリを Hub の在庫に戻す。
   **この「無応答タイムアウト」が Hub/Edge 間の唯一の乖離検知手段**である。

**アイテム増殖の防止:** `TransferBuffer` から取り出した時点で必ず `state = IN_FLIGHT` にし、
`ARRIVED` になるまで**二度と取り出さない**（同一 `localId` の二重処理を禁止）。
Hub 側は「Edge が `ARRIVED` を返した時点」でのみ `hubOrderId` を完了扱いにする。完了扱いにした後、
同じ `localId` で再度 `ARRIVED` を受けても **無視する**（上流の `resolveInTransit` の
「重複 ACK 拒否」, L552-565 と同じ防御思想）。

---

## 12. マルチプレイでのアクセス制御

### 事実

- 既存の GUI は `ServerPlayer.openMenu(...)` + `ScreenHandler`。パケットは
  `PacketValidation.ifPlayerCanReach(player, pos, PipeMenuValidity.MAX_REACH)` で距離制限
  （`pipe/network/packet/PacketValidation.java` L27-37）。
- サーバ側の権限（OP・チーム）の概念は既存コードに見当たらない。

### 設計

| 操作 | 権限 |
|---|---|
| ペア ID の表示・変更 | 隣接して開いたプレイヤー（既存 `MAX_REACH` と同じ距離制限）。**構築者を記録**し、構築者と OP のみ変更可 |
| 在庫検索 | 隣接して開いたプレイヤー（距離制限） |
| 注文 | 同上。1 プレイヤーあたりの未処理注文数・量に上限 |
| Edge が受け取ったアイテム | Edge Gateway のすぐ隣のインベントリに入る。アクセス制御はバニラのコンテナ権限に従う |

- Gateway の `pairId` は **サーバ管理者が OP コマンド**（`/logistics gateway pair <id>`）でも設定できるようにする
  （GUI 実装が遅れてもテスト可能にするため）。

**事実との対応:** `PacketValidation` は `PipeBlockEntity` 限定（L33-35）。Gateway 用に
`ifPlayerCanReachBlockEntity(player, pos, predicate)` 相当の小さなヘルパを
`pipe/remote/RemoteGatewayPackets.java` に自前で持つ（上流の `PacketValidation` は package-private なので
`pipe.network.packet` 外から使えない。`implementation-options.md` の「上流は登録のみ」制約を守るため、
**上流の `PacketValidation` は変更しない**）。

---

## 13. ディメンション間転送の追加コスト

### 設計見積り

| コスト | 見積り | 根拠 |
|---|---|---|
| 状態の保持 | Gateway ペアごとに `HubStockCache`（~40 B × アイテム種数）と `RemoteOrderTable` | 1,000 種なら ~40 KB/ペア |
| 毎 tick の処理 | `Edge` が `TransferBuffer` から 1 エントリ取り出して `IItemStorage.insert` | 大規模は不可（意図的にレート制限） |
| 在庫スナップショット転送 | 20 tick ごとに 1 回、~40 KB（NeoForge の PAYLOAD） | ネットワーク帯域は問題なし |
| NBT サイズ | `TransferBuffer` の `ItemStack.CODEC`。1 エントリ ~100 B。64 エントリで ~6 KB | チャンク保存に影響なし |
| チャンクのロード | **Gateway はチャンクローダーを持たない。** 片側がアンロードされると**その方向の転送は止まる**（要求仕様の「独自チャンクローダー禁止」を守るため） | — |
| メモリ | ペアあたり数十 KB。10 ペアでも数百 KB | — |

> **注意（事実）：** 上流の物流ネットワーク自体もチャンクローダーを使っていない
> （`architecture-analysis.md` §11）。Gateway も同じ前提に乗る。片側がアンロードされると
> 転送が止まることは**仕様として明記**する。

---

## 14. クラス設計（パッケージ単位）

```
com.logistics.pipe.remote
├─ block
│   ├─ HubGatewayBlock.java            // Block, IItemStorage プロバイダ, onRemove フック
│   └─ EdgeGatewayBlock.java
├─ entity
│   ├─ HubGatewayBlockEntity.java      // BaseBlockEntity
│   │    - CommunityPairKey
│   │    - HubStockCache
│   │    - RemoteOrderTable
│   │    - GatewayTransferBuffer
│   │    - tick(): 在庫更新, 注文発行, 配送観測, タイムアウト
│   └─ EdgeGatewayBlockEntity.java     // BaseBlockEntity
│        - pairId
│        - RemoteOrderTable
│        - GatewayTransferBuffer
│        - tick(): 注文送信, 到着処理
├─ protocol
│   ├─ RemoteSnapshot.java             // 在庫スナップショット（record）
│   ├─ RemoteOrderRequest.java         // (pairId, remoteOrderId, item, amount, kind)
│   ├─ RemoteOrderAck.java             // (remoteOrderId, state, hubOrderId, amount)
│   └─ RemoteGatewayPackets.java       // PAYLOAD 定義（server→client は GUI 用のみ）
└─ compat
    └─ RemoteGatewayAccess.java        // ペアリング・OPコマンド用フック
```

**継承の指針:** `HubGatewayBlockEntity` / `EdgeGatewayBlockEntity` は
`MachineEntity` ではなく **`BaseBlockEntity`** を基底にする（`MachineEntity` は `machine` サブシステムの
ブロック entity 型登録を要求するため。`PowerJunctionBlockEntity` が `MachineEntity` なのは、
動力源として `MachineBuilder` の恩恵を受けるためである）。ただし
**`implements PipeConnection`** と **`implements NetworkTopologyListener`** は必ず持つ。
`getConnectionType(Direction)` は「隣接がパイプか」を `PipeConnectionLookup` で確認せず、
**常に `INVENTORY` を返す**（`PowerJunction` の `POWER` と同型）。

`common/src/client/.../remote/` に `RemoteGatewayScreen` / `RemoteStockScreen` を置く。
`neoforge` 側は `NeoForgeClientSetup` に **画面と MenuType を 1 行ずつ追記**（`implementation-options.md` 7.1）。

---

## 15. 通信経路（Hub ↔ Edge）

**設計:** Hub と Edge は **同一サーバプロセス内**にある（別サーバではない）。
要求仕様は「中央倉庫」と「拠点」であり、Minecraft のサーバは 1 つ。
したがって **パケットを使わない。`GatewayPairRegistry` を介した直接メソッド呼び出し**にする。

```
EdgeGatewayBlockEntity.onTick()
  → GatewayPairRegistry.findHub(pairId)     // BlockEntity 参照（ロード済みのみ）
  → hub.handleOrder(request)                 // 同期的、同一スレッド（サーバ tick）
```

**事実との対応:** `NetworkRegistry` が `Level` をキーにした静的マップで、同じプロセス内で
`getAllLevels()` を走査する設計（`NetworkRegistry.tickNetworks(MinecraftServer)` L264-268）と
整合する。**別プロセス間（BungeeCord / Velocity の別サーバ）の転送は今回のスコープ外**。

この設計により、要求仕様の「転送途中の接続切断」は **「片側のチャンクがアンロードされた」
「ブロックが破壊された」** の 2 つに縮約される（ネットワーク切断は存在しない）。
それでも `TransferBuffer` は非同期 FIFO として動くので、**tick を跨いだ状態**は NBT に残る。

---

## 16. 要求仕様の「意図的に対応しない機能」との整合

| 対応しない機能 | 設計上の担保 |
|---|---|
| Hub/Edge の NetworkGraph 完全統合 | Gateway はグラフに入らない（§1） |
| Edge 在庫・加工能力の Hub 公開 | Hub Gateway は Edge の在庫を**読まない**。`getAllAvailableItems` は Hub 側ネットワークのみ |
| Edge 間直接ルーティング | ペアは 1 対 1。`GatewayPairRegistry` に Edge→Edge の経路が無い |
| Edge を経由した中継配送 | Gateway は他の Gateway を隣接パイプとして認識しない（§8） |
| Hub→Edge の未注文配送 | Hub は `remoteOrderId` のある `TransferEntry` しか送らない |
| Edge を Hub の Default Route にする | シンク登録をしない（`SinkModule` を付けない） |
| 電力・流体の転送 | `TransferEntry` は `ItemStack` のみ。`FluidOrderBook` には触れない |
| 独自チャンクローダー | 持たない（§13） |

---

## 17. 未解決事項（実装前に確定させる）

1. **`ProviderModule` の `IItemStorage` 越しの在庫広告**: Phase 2 で `RemoteInventoryView` を
   `ProviderModule` の隣接インベントリとして扱った場合、`aggregateInventoryItems` が
   Gateway の在庫をどう見るか（`extractableContents` は `extract(..., simulate=true)` で
   「取り出せるか」を試す, `ProviderModule` L682-697）。Gateway の在庫が「Edge が持ってよい分」しか
   返さないようにする必要がある。
2. **`getAvailableAmount` の `Long.MAX_VALUE` 判定**（§3）: クラフタが 1 つでもあれば `MAX_VALUE` になる。
   「材料が無くて実際には作れない」ケースは `getMissingIngredients` の結果で区別する。
   そのコストの見積り（アイテム種ごとに材料木を走査する）は `test-plan.md` の性能テストで確認。
3. **`onDispatch` の戻り値 `-1`（deferred）** の扱い: Gateway の `IItemStorage` は `onDispatch` を
   持たないので、`ProviderModule` 経由のディスパッチでは `-1` が使えない。
   Gateway 自身が注文を処理する設計（§5）なので影響は無いが、Phase 2 では注意。
4. **GUI（`ScreenHandler`）の実装量**: 既存の `RequesterScreenHandler`（`pipe/ui/`）を参照実装とする。
   在庫検索 UI は検索インデックスをどう持つか（`HubStockCache` のスナップショットを
   クライアントに送るか、サーバに検索させるか）を決定する必要がある。**推奨はサーバサイド検索**
   （クライアントに全在庫を送らない）。これは `RemoteGatewayPackets.SearchQuery` 相当。

---

## 18. 設計方針の改訂（Phase 1・2 実装時に確定）

Phase 0 の調査後、オーナー判断で以下の方針を確定した。本書の該当節はこの方針を優先する。

1. **物理転送が先、注文委譲が後。** Phase 1・2 では転送基盤だけを作り、在庫公開・注文委譲・
   自動クラフト・専用 Supplier は作らない。§5・§7 の注文まわりは Phase 3 以降の設計として読む。
2. **既存 Requester / Supplier との透過統合は任意だが、遠隔地への自動補充は必須。**
   透過が難しければ専用の Remote Supplier を実装してよい（§4 の「完全には実現しない」を前提に、
   必須要件を遠隔補充として満たす）。Phase 2 では未着手。
3. **Hub / Edge 間は同一サーバスレッド内の直接メソッド呼び出し。** §15 の方針を維持する。
   同一 tick で完了できる箇所に ACK や非同期機構を入れない。
4. **転送不能時はバッファ保持。タイムアウトでドロップしない。** §10 の「deadlineTick により
   LOST → ドロップ」は撤回する。`GatewayTransferBuffer` に期限は持たせない。
5. **実際に移動したアイテムだけを転送済みとし、二重所有を防ぐ。** `TransferEntry.owner` を
   唯一の所有権表示とし、`takeOwnedBy`（所有者のみ取り出し可・取り出し後はバッファに不在）で
   二重取り出しを構造的に不可能にした（§10・§11 の実装）。
6. **上流変更ゼロを絶対条件にしない。** 登録追記・コマンドツリーへの 1 行追記・
   `MinecraftTestEnvironment` へのテスト用ヘルパ追加は行った。`pipe/network` のロジックは無変更。
7. **未実体化のリモート在庫を物理在庫として偽装しない。** Gateway が `IItemStorage` として
   公開するのは**受領済みの実スロット（9 枠）のみ**で、Hub の在庫を Edge から直接 extract できる
   仮想棚は作らない（§4 Phase 1 の判断を継続）。
8. **チャンクアンロードは登録解除のみ。** `setRemoved` でディレクトリから外し、アイテムは NBT に残す。
   ブロック破壊時のみ `onRemove` でドロップする（`PipeBlockEntity` の `setRemoved` コメントに倣う）。

---

## 19. レビュー指摘への対応と Phase 3 の確定事項

Phase 1・2 のレビュー（PR #1）を受けて、以下のとおり設計を改めた。

### 同一ディメンションの扱い

**撤回:** 「同一次元のペアは常に拒否する」という §1・§8 の判断は誤りだった。要求は
「同一ネットワークの統合」を避けることであり、座標の一致は無関係である。

**確定:** ペアの両端が**同一の生きた `ILogisticsNetwork`** に載っている場合のみ転送を停止する。
判定は毎 tick `GatewayNetworkResolver` が行い、隣接パイプの `PipeBlockEntity#getNetwork()` から
`ILogisticsNetwork#getId()` を集めて行う。したがって:

- パイプの敷設・撤去でネットワークが結合しても、その tick から転送が止まる。
- 分離されれば自動的に再開する。ペアの付け直しは不要。
- ゲートウェイが 2 つ以上の異なるネットワークに隣接する場合は `AMBIGUOUS` として転送しない
  （どちらに送るべきか決められないため、推測しない）。
- チャンクの強制ロードはしない。隣接が未ロードなら `DISCONNECTED` 扱い。

### 部分転送とアイテムの所有

**撤回:** 「取り出して戻す（take → handOver）」方式。戻し先の空きが無いと残量が所有者を失う。

**確定:** `GatewayTransferBuffer#consume(id, owner, amount)` で**その場減算**する。
実際に受信側へ入った分だけを減算し、それ以外はエントリを一切変更しない。

### ペア変更と宛先

- `TransferEntry.destination` と現在の相手が一致しないエントリは配送しない。
- 未配送エントリがある間は `setPairId` を拒否する。
- ペア ID 変更時は**旧 ID の登録を先に削除**してから再登録する。
- Registry 登録は冪等（同じエンドポイントを何度登録しても結果が変わらない）。
- 同一エンドポイントのロール重複は引き続き拒否する。

### 永続化

- `GatewayTransferBuffer#onChange` により、全変更点で BlockEntity の `setChanged` が走る。
- 読み込めなかった NBT タグは `unreadable` として保持し、次回保存で書き戻す。黙って消去しない。
- サーバ停止時に Registry をクリアする。

### Phase 3 の構造

3 つの保存域を明確に分ける。

| 保存域 | 所有者 | 用途 |
|---|---|---|
| 送信キュー (`EdgeSendQueue`) | Edge | 中央へ送るために預かったもの。未受領 |
| 転送バッファ (`GatewayTransferBuffer`) | 送信側 | 輸送中。宛先付き |
| 受領スロット | 受信側 | 到着済み。パイプが取り出すか、Hub がネットワークへ投入する |

Hub は受領アイテムを**未経路アイテムとして隣接物流網へ投入**し、既存の Sink / Default Route に
収納させる。Hub 自身は配送先を決定しない（遠隔地のシンクを知る必要がなくなるため）。

**重要な発見:** `NetworkRouterModule` は未経路アイテムに RF を消費し、**電力が無いと
`RoutePlan.drop()` する**。また `SinkResolver` は「空きのあるシンクが無い」場合でも満杯のシンクへ
フォールバックする。したがって Hub は投入前に `findSinkWithRoomFor` で空きを確認し、
空きが無ければ投入しない（保持して再試行する）。この 2 点はテストで固定してある。
