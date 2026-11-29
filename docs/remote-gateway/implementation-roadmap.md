# Remote Gateway — 実装ロードマップ（`mc/1.21.1`）

推奨方式（案 C）に基づく段取り。各フェーズは**単独でビルド・テストが通る**単位に切る。
「機能実装にはまだ着手しない」制約により、本書は**計画のみ**であり、ここに書かれた変更は
まだ実施していない。

---

## 0. 前提（Phase 0 で確定したこと）

| 項目 | 値 |
|---|---|
| ベースコミット | `55a6c89a468fae1924510365d51f2bf384092aab`（`upstream/mc/1.21.1`） |
| 作業ブランチ | `mc/1.21.1-remote`（独自開発）/ `remote-gateway-research`（調査資料） |
| 上流追従ブランチ | `mc/1.21.1`（`upstream/mc/1.21.1` を tracking） |
| ビルド | JDK 21（Temurin 21.0.13.1+2）+ Gradle 9.9.2 wrapper |
| ベースライン | `:neoforge:build` 成功 / `unitTest` 2,560 件中 12 件は並列 fork 由来の flaky / GameTest 363/363 |
| 設計制約 | 上流ファイルは「登録追記」と「リソース追加」のみ。`pipe/network` と `core/lib/network` は無変更 |
| 対象ローダー | NeoForge のみ動作保証。Fabric はビルド確認のみ（`remapJar` 成功を確認済み） |

> **ブランチ名について（判断記録）:** 当初の予定名 `docs/remote-gateway-research` は、
> リポジトリが上流由来の **`docs` ブランチ**（プレイヤー wiki の管理用）を既に持つため、
> Git の ref 名前空間の制約で同一リモートに共存できない（`directory file conflict`。
> `refs/heads/docs` と `refs/heads/docs/...` は同時に存在できない）。
> 既存ブランチを変更しない方針を優先し、**ローカル・fork とも `remote-gateway-research`** に統一した。
> 既存の `docs` ブランチには一切変更を加えていない。

---

## 1. フェーズ全体像

| Phase | 内容 | 新規ファイル | 既存変更 | 検証 | 目安 |
|---|---|---|---|---|---|
| **0** | 調査・設計（**本書の範囲**） | `docs/remote-gateway/*.md` ×5 | なし | ドキュメントレビュー | 済 |
| **1** | 通信なしの Hub 骨格 | ~6 | 2（登録 + ServiceLoader） | 既存 363 件 + `check*` | 小 |
| **2** | 通信なしの Edge 骨格 / ペアリング | ~5 | 1 | TU-1〜4, TU-8 | 小 |
| **3** | 在庫公開と検索 | ~3 | 1 | TG-3〜5, TU-5〜6 | 中 |
| **4** | Edge→Hub の注文委譲（クラフト含む） | ~3 | 0 | TG-1, TG-7, TG-15, TU-3 | 中 |
| **5** | 転送バッファと Edge→Hub 収納 | ~3 | 0 | TG-2, TG-14, TU-1, TU-2, TU-10 | 中 |
| **6** | ライフサイクル（破壊・再起動・タイムアウト） | ~2 | 0 | TG-11, TG-12, TG-13, TU-9 | 中 |
| **7** | GUI（在庫検索・注文）とアクセス制御 | ~6 | 3 | TG-16 | 大 |
| **8** | Requester/Supplier の透過利用（任意） | ~2 | 0 | TG-2 の再走 + 回帰 | 大 |

**目安欄は「既存コードベースの規模に対する相対的な大きさ」であり、人日ではない。**

---

## 2. Phase 1 — 通信なしの Hub 骨格

**目的:** `HubGatewayBlock` + `HubGatewayBlockEntity` を登録し、隣接パイプの
`ILogisticsNetwork` を毎 tick 解決できるようにする。まだ何も転送しない。

**新規**
| ファイル | 内容 |
|---|---|
| `common/src/main/java/com/logistics/LogisticsRemote.java` | `DomainBootstrap` 実装（`initCommon()` でブロック/アイテム/BE/メニューを登録） |
| `common/.../pipe/remote/HubGatewayBlock.java` | `PipeConnection` で隣接パイプと接続。`hasAnalogOutputSignal` は無し。破壊時に `HubGatewayBlockEntity.onGatewayRemoved` を呼ぶ |
| `common/.../pipe/remote/entity/HubGatewayBlockEntity.java` | `BaseBlockEntity` 派生。`neighborNetwork()`（毎 tick `NetworkRegistry.getNetwork(level, neighborPipe)` で解決） |
| `common/.../pipe/remote/GatewayPairRegistry.java` | `Map<String, GatewayEndpoint>`。登録/解除/解決 |
| `common/src/main/resources/assets/logistics/blockstates/hub_gateway.json` | 仮 blockstate |
| `common/src/main/resources/assets/logistics/models/block/hub_gateway.json` | 仮モデル（既存テクスチャ流用） |
| `common/src/main/resources/data/logistics/recipe/hub_gateway.json` | レシピ |
| `common/src/main/resources/lang/en_us.json` への追記 | 表示名 |

**既存変更**
| ファイル | 変更 | 行数 |
|---|---|---|
| `common/src/main/resources/META-INF/services/com.logistics.core.bootstrap.DomainBootstrap` | 末尾に `com.logistics.LogisticsRemote` を追加 | +1 |
| `common/src/main/java/com/logistics/LogisticsPipe.java` | `BLOCK.HUB_GATEWAY` / `BLOCK_ENTITY.HUB_GATEWAY` を**ファイル末尾の専用セクション**に追記 | +5〜10 |

**検証**
```bash
./gradlew checkImportBoundaries
./gradlew :neoforge:build -x test
./gradlew :neoforge:runGameTestServer          # 363 件のまま通ること
./gradlew :common:test --tests 'com.logistics.resource.contract.*'
```

**完了基準:** Gateway を設置でき、設置先の隣接パイプの `PipeNetwork` をログに出せる。
既存 363 件が不変で通る。

**リスク:** `LogisticsPipe.java` の登録箇所が上流で頻繁に伸びる（`implementation-options.md` B9）。
→ **専用セクションをファイル末尾に置き、上流の登録行とは混ぜない**。

---

## 3. Phase 2 — Edge 骨格とペアリング

**新規**
- `pipe/remote/EdgeGatewayBlock.java` / `entity/EdgeGatewayBlockEntity.java`
- `pipe/remote/GatewayLink.java`（`record(levelKey, hubPos, edgePos, pairId)`）
- `pipe/remote/GatewayPairRegistry` の検証ロジック（TU-8）
- `pipe/remote/RemoteGatewayCommands.java`（`/logistics gateway pair <id>`、テスト用にも使う）

**既存変更:** `LogisticsPipe.java` の登録追記のみ。

**検証:** TU-8（同一 pairId 重複 / 同一次元自己ペアの拒否）。TG-3（別ネットワーク）。

**完了基準:** 2 つの Gateway が同じ `pairId` でリンクし、リンク状態をログ/GUI なしで確認できる。

---

## 4. Phase 3 — 在庫公開と検索

**新規**
- `pipe/remote/HubStockCache.java`（20 tick 更新、`generation`、`available > 0` のみ）
- `pipe/remote/dto/RemoteSnapshot.java`（`record(pairId, generation, capturedAt, List<ItemEntry>)`）
- `pipe/remote/dto/RemoteStockQuery.java`

**既存変更:** なし

**検証:** TG-3, TG-4, TG-5, TG-7 / TU-5, TU-6。

**完了基準:** Hub 側の在庫が Edge から「検索できる」が、Edge の在庫は Hub に出ない。
`getAvailableAmount` によるクラフト可否の判定が edge で使える。

**注意:** クラフト可能アイテムの一覧化は `getAllAvailableItems` では不可能
（`architecture-analysis.md` §3 の `available == 0` 規約）。**検索時の `getAvailableAmount` で判定する**
方式に固定する。もし一覧性が必要なら、上流に「クラフタ出力一覧」の公開 API を足す案 B に
移行する判断ポイントになる。

---

## 5. Phase 4 — Edge→Hub の注文委譲

**新規**
- `pipe/remote/RemoteOrderTable.java`
- `pipe/remote/RemoteOrderDispatch.java`（`network.placeOrder(x, n, hubNeighborPipePos, FULL)` を発行）

**既存変更:** なし（`CraftingModule` / `NetworkController` をそのまま使う）

**検証:**
- TG-1: まず `placeOrder` の配送が Gateway 隣接パイプの位置を destination として
  正しく Gateway に届くかを観測する（`proposed-design.md` §6 の未解決事項）。
- TG-15: 中央クラフトの委譲。
- TU-3: 二重発行の防止。

**完了基準:** Edge からの注文が Hub の在庫から引き出され、Edge に届く。
中央クラフトも同様に動く。注文の重複発行が起きない。

**ブロッカー解消ポイント:** TG-1 の結果次第で `requester` の指定方法（Gateway 隣接パイプ位置か、
Gateway 自身をインベントリとして `IItemStorage` を公開するか）を確定する。

---

## 6. Phase 5 — 転送バッファと Edge→Hub 収納

**新規**
- `pipe/remote/GatewayTransferBuffer.java`（上限、NBT、二重取り出し禁止）
- `pipe/remote/GatewayItemStorage.java`（`IItemStorage` 実装。`insert` は空きが無ければ 0）

**既存変更:** なし

**検証:** TU-1, TU-2, TU-10（総量不変）/ TG-2（バックプレッシャー）/ TG-14（Edge→Hub 収納）。

**完了基準:** Edge のアイテムが Hub の物流網に入る。バックプレッシャーでアイテムが消えない。
総量保存が単体テストで証明される。

---

## 7. Phase 6 — ライフサイクル

**新規**
- `pipe/remote/GatewayLifecycle.java`（破壊時ドロップ、タイムアウト、再起動後の `LOST` 復帰）

**既存変更:** なし

**検証:** TG-11（チャンクローダー解除/復元）、TG-12（再起動相当の NBT 往復）、TG-13（破壊時ドロップ）、
TU-9（タイムアウトで `cancelOrder`）。

**完了基準:**
- どの時点で Gateway を壊しても、バッファ内アイテムが**合計数一致で**床/チェストに残る。
- サーバ再起動で `hubOrderId` は失われるが、アイテムは失われない（在庫に戻る or 床に残る）。

---

## 8. Phase 7 — GUI とアクセス制御

**新規**
- `common/.../pipe/remote/menu/HubGatewayMenu.java` / `EdgeGatewayMenu.java`（`AbstractContainerMenu`）
- `common/src/client/java/com/logistics/client/remote/RemoteStockScreen.java` / `GatewayPairScreen.java`
- `pipe/remote/packet/RemoteGatewayPackets.java`（検索クエリ、注文、ペアリング）
- アイテム/メニュー型の登録

**既存変更**
| ファイル | 変更 |
|---|---|
| `LogisticsPipe.java`（または `LogisticsRemote.java` 内） | MenuType 登録 |
| `neoforge/.../NeoForgeClientSetup.java` | スクリーン登録（`RegisterMenuScreensEvent` 相当） |
| `neoforge/.../NeoForgePacketRegistration.java` | ペイロード型登録 |
| `common/src/client/.../LogisticsClientBootstrap`（相当） | クライアント側の画面登録 |

**検証:** TG-16（距離外操の拒否）。既存 GUI の回帰（Requester/Supplier の画面が壊れない）。

**完了基準:** GUI で在庫を検索して注文できる。距離外からは操作できない。

---

## 9. Phase 8 — Requester/Supplier の透過利用（任意・見送り可能）

**目的:** 要求仕様の「可能なら既存の Requester および Supplier から透過的に利用できる」を満たす。

**新規**
- `pipe/remote/RemoteInventoryView.java`（`IItemStorage`）。Edge 側のパイプに隣接させ、
  `RequesterModule` / `SupplierModule` が「Hub の在庫」を普通の棚として見られるようにする。

**既存変更:** なし

**判断条件（見送り判断）:**
`proposed-design.md` §4 の通り、`getOrderedAmountFor` の二重会計を吸収する必要がある。
**TG-2（満杯時のバックプレッシャー）と TG-7（未注文配送なし）が Phase 5 で安定した後**に着手する。
要求仕様は「可能なら」なので、Phase 4〜6 の完成をもって「Pass 案」とする。

---

## 10. 変更予定ファイル一覧（推奨案の全体）

### 10.1 変更予定（既存ファイル）

| ファイル | 変更予定 | 侵襲度 |
|---|---|---|
| `common/src/main/resources/META-INF/services/com.logistics.core.bootstrap.DomainBootstrap` | `com.logistics.LogisticsRemote` を 1 行 | 極小 |
| `common/src/main/java/com/logistics/LogisticsPipe.java` | ブロック/アイテム/BE の登録を末尾の専用セクションに追記 | 小（衝突中） |
| `common/src/main/resources/assets/logistics/lang/en_us.json` | 翻訳キー追記 | 小 |
| `neoforge/src/main/java/com/logistics/neoforge/NeoForgeClientSetup.java` | スクリーン登録 1 行（Phase 7） | 小 |
| `neoforge/src/main/java/com/logistics/neoforge/NeoForgePacketRegistration.java` | ペイロード登録（Phase 7） | 小 |

**変更しない（明示）:** `pipe/network/*`（`PipeNetwork`, `NetworkController`, `NetworkRegistry`,
`SinkResolver`, `JobCoordinator`, `ProviderDispatchQueue`）、`core/lib/network/*`、`pipe/modules/*`
（`ProviderModule`, `RequesterModule`, `SupplierModule`, `CraftingModule`）、`pipe/runtime/PipeRuntime.java`、
`pipe/block/entity/PipeBlockEntity.java`。

### 10.2 新規追加（推奨案の全体）

```
common/src/main/java/com/logistics/
├─ LogisticsRemote.java                     (DomainBootstrap)
└─ pipe/remote/
   ├─ GatewayLink.java
   ├─ GatewayPairRegistry.java
   ├─ HubStockCache.java
   ├─ RemoteOrderTable.java
   ├─ RemoteOrderDispatch.java
   ├─ GatewayTransferBuffer.java
   ├─ GatewayItemStorage.java
   ├─ GatewayLifecycle.java
   ├─ RemoteInventoryView.java              (Phase 8)
   ├─ RemoteGatewayCommands.java
   ├─ block/HubGatewayBlock.java
   ├─ block/EdgeGatewayBlock.java
   ├─ entity/HubGatewayBlockEntity.java
   ├─ entity/EdgeGatewayBlockEntity.java
   ├─ dto/RemoteSnapshot.java
   ├─ dto/RemoteStockQuery.java
   ├─ dto/RemoteOrderRequest.java
   ├─ dto/RemoteOrderAck.java
   ├─ menu/HubGatewayMenu.java                 (Phase 7)
   ├─ menu/EdgeGatewayMenu.java                (Phase 7)
   └─ packet/RemoteGatewayPackets.java         (Phase 7)

common/src/client/java/com/logistics/client/remote/
├─ RemoteStockScreen.java
└─ GatewayPairScreen.java

common/src/test/java/com/logistics/remote/        (TU-1 〜 TU-10)
common/src/gametest/java/com/logistics/gametest/remote/  (TG-1 〜 TG-16 の共有ボディ)
fabric/src/gametest/.../remote/*GameTest.java             (薄いラッパー)
neoforge/src/gametest/.../remote/*GameTestRegistration.java

common/src/main/resources/assets/logistics/blockstates/{hub,edge}_gateway.json
common/src/main/resources/assets/logistics/models/block/{hub,edge}_gateway.json
common/src/main/resources/data/logistics/recipe/{hub,edge}_gateway.json
```

**概算規模:** 新規 ~2,500〜3,500 行（GUI とテスト込み）。上流への変更は ~10 行。

---

## 11. 実装上のブロッカー（優先順位つき）

| # | ブロッカー | 解消フェーズ | 解消方法 |
|---|---|---|---|
| B-1 | 配送完了通知の購読 API が上流に無い | Phase 4 | 隣接インベントリ受け取り + `getOrderedAmountFor` 観測で代替。TG-1 で実証 |
| B-2 | `Order.requester` に次元が無い | Phase 2 | Gateway ペア ID を別軸に持つ |
| B-3 | ネットワーク UUID が永続化されない | Phase 1 | 毎 tick `NetworkRegistry.getNetwork` で解決。キャッシュ禁止 |
| B-4 | 分割後に古い `PipeNetwork` を掴む恐れ | Phase 1 | `NetworkTopologyListener` 実装 + 毎 tick 解決 |
| B-5 | `setRemoved()` がチャンクローダー解除でも呼ばれる | Phase 6 | 破棄処理は `onRemove` のみ |
| B-6 | Hub/Edge の会計が分離する | Phase 4 | `RemoteOrderTable` で「誰が待っているか」だけを持つ |
| B-7 | クラフト可アイテムの一覧が取れない | Phase 3 | 検索時に `getAvailableAmount` で判定。一覧性が必要なら案 B |
| B-8 | `IItemKey` はデータコンポーネント込み | Phase 5 | `ItemStack.CODEC` で NBT 化（`ProviderModule` L271 と同型） |
| B-9 | `LogisticsPipe.java` が上流で頻繁に伸びる | 全フェーズ | 末尾専用セクション + 上流追従時の手動解消 |
| B-10 | ドメイン隔離（`pipe` → 他ドメイン import 禁止） | Phase 1 | `com.logistics.pipe.remote` に閉じる |

---

## 12. 上流追従手順

`mc/1.21.1` は上流の maintenance/backport 対象（`AGENTS.md`）。

```bash
# 1) 上流の更新を取り込む（追従ブランチ）
git fetch upstream --prune
git checkout mc/1.21.1 && git merge --ff-only upstream/mc/1.21.1

# 2) 開発ブランチへ取り込む（merge or rebase は運用で選ぶ）
git checkout mc/1.21.1-remote
git merge mc/1.21.1        # 衝突は登録表とリソースが中心

# 3) 検証（既存が壊れていないか、が主目的）
./gradlew :neoforge:build -x test
./gradlew :common:test --tests 'com.logistics.pipe.network.*' --tests 'com.logistics.remote.*'
./gradlew checkImportBoundaries checkFeatureTestParity
./gradlew :neoforge:runGameTestServer
```

**上流追従時のチェックリスト**
- [ ] `pipe/network/*` と `core/lib/network/*` に上流の変更が入ったか → 入った場合、
      Gateway が依存している API（`placeOrder`, `getOrderedAmountFor`, `getAllAvailableItems`,
      `getMissingIngredients`, `cancelOrder`, `NetworkRegistry.getNetwork`）の意味が変わっていないか確認。
- [ ] `LogisticsPipe.java` の登録表の衝突を解消したか（Gateway の行が消えていないか）。
- [ ] リソース契約テスト（`com.logistics.resource.contract.*`）が通るか。
- [ ] GameTest の件数が 363 + 追加分のままか（`TESTING.md`: 件数減少は登録漏れの兆候）。

---

## 13. 推奨案の「やらないこと」の明文化

実装フェーズに入ったときも、次は意図的に作らない（`proposed-design.md` §16 と対応）。

- 分散トランザクション / 2 相コミット / 分散ロック
- Gateway を `NetworkGraph` のノードにする
- Hub↔Edge の差分同期プロトコル（フルスナップショットのみ）
- 別サーバ（Velocity/BungeeCord）間の転送
- チャンクローダー / `ChunkTicket`
- Hub を通過する Edge 間のルーティング

---

## 14. 成果物の置き場所

```
docs/remote-gateway/
├─ architecture-analysis.md    既存アーキテクチャの分析（事実/推定の区別つき）
├─ implementation-options.md   方式 A/B/C の比較と推奨（案 C）
├─ proposed-design.md          Hub/Edge の具体設計
├─ test-plan.md                既存環境の検証結果 + 追加テスト計画
└─ implementation-roadmap.md   本ファイル（段取り・侵襲度・ブロッカー）
```

---

## 15. 実装状況（Phase 1・2 完了時点）

方針改訂（`proposed-design.md` §18）を反映した結果、当初のフェーズ順を組み替えた。
**物理転送を Phase 2 として先行**させ、在庫公開・注文委譲・クラフト・専用 Supplier は Phase 3 以降へ。

| Phase | 当初 | 実施状況 |
|---|---|---|
| 1 Gateway 基盤 | ブロック/BE/登録/ペアリング/隣接検出/重複拒否/チャンク/次元識別/コマンド | **完了** |
| 2 基本アイテム転送 | 双方向転送/有界バッファ/NBT/バックプレッシャ/切断時停止/破壊時回収/誤配送禁止 | **完了** |
| 3 | 在庫公開と検索 | 未着手 |
| 4 | 注文委譲・中央クラフト | 未着手 |
| 5 | （Phase 2 に前倒しで実施） | 上記に統合 |
| 6 | ライフサイクル | 破壊時回収・NBT 永続は **Phase 2 で完了**。再起動跨ぎの注文復帰は Phase 4 で必要 |
| 7 | GUI | 未着手（コマンドで代替） |
| 8 | Requester/Supplier 透過 | 未着手。遠隔自動補充は Phase 3 の専用 Remote Supplier として実装予定 |

### 実装で確定した設計判断

- **Gateway はパイプではない。** `PipeBlockEntity` を継承せず、`BaseBlockEntity` +
  `PipeConnection`（`INVENTORY` 面）として隣接パイプに在庫として見える。グラフには参加しない。
- **`IItemStorage` が公開するのは受領済みの 9 スロットのみ。** Hub 在庫を仮想棚として
  extract 可能にしない（方針 7）。
- **所有権は `TransferEntry.owner` のみ。** `takeOwnedBy` は所有者以外を拒否し、取り出した
  エントリはバッファから消えるため二重転送は構造的に起きない。実際に insert が成功した分だけ
  転送済みとし、失敗・部分受領の残りは `handOver` で送信側に戻す。
- **バッファに期限を持たせない。** 転送不能でも保持し、破壊時のみドロップする（方針 4・8）。
- **同一次元のペアは本番では拒否する。** 同じネットワーク上で循環するため。GameTest は
  構造物が 1 次元に閉じるので `linkForTesting` でこのガードのみを外して検証する
  （レジストリの他の検証＝重複拒否・片側欠落は本番と同じ経路を通る）。
- **上流への変更は最小。** `LogisticsPipe`（登録追記）、`LogisticsCommandTree`（1 行）、
  `MinecraftTestEnvironment`（テスト用 `registries()` 追加）、`BlockMapColorTest`（分類追記）のみ。
  `pipe/network/*` と `core/lib/network/*` のロジックは無変更。

### 残存する課題（Phase 3 以降への引き継ぎ）

1. **配送完了の購読 API が無い。** Hub が「ネットワークの注文として出した分」の完了を
   知る手段は `getOrderedAmountFor` の観測しかない。Phase 4 で必要になった時点で、
   上流に小さな listener を追加するか（案 B の部分採用）、Gateway 自身が隣接インベントリ
   受け取りで完結させるかを決める。
2. **クラフト可否の列挙ができない。** `getAllAvailableItems` はクラフタを 0 として混ぜるため、
   「作れるアイテム一覧」は検索時の `getAvailableAmount` で判定する（Phase 3）。
3. **GUI が無い。** ペアリングは `/logistics gateway pair ...` のみ。
4. **同一次元ペアを許可しない**ため、1 次元サーバでは検証できない（意図的）。
5. **`unitTest` の並列 fork フレークは未解決。** 既知の `CrashReportNotifier` はベース
   コミットでも失敗することを確認済み（`stash` して再現）。今回のブロッカーではない。
