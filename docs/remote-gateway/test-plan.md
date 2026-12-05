# Remote Gateway — テスト計画（`mc/1.21.1`）

本ドキュメントは「まず既存の検証環境を測定し、その上に Gateway の検証を追加する」ための計画である。
環境の実測結果（Phase 0-D）と、Gateway 用に追加するテスト（TG-*）を分けて記す。

---

## Part A. 開発環境の検証（Phase 0-D の実測結果）

### A.0 環境

| 項目 | 実測値 | 備考 |
|---|---|---|
| OS | Linux 5.15.167.4 WSL2 (x86_64) | |
| CPU | 32 論理コア | Gradle `maxParallelForks = availableProcessors/2` = 16 |
| メモリ | 47 GiB | `org.gradle.jvmargs=-Xmx1G` |
| システム既定 JDK | OpenJDK 25.0.5.1 | `java -version` |
| **ビルド用 JDK** | **Temurin 21.0.13.1+2** | `/usr/lib/jvm/java-21-openjdk-amd64` は `openjdk-21-jre` のみで **javac が無い**。Gradle toolchain が `does not provide the required capabilities: [JAVA_COMPILER]` で失敗するため、ユーザーローカルに JDK を展開した |
| Gradle | 9.9.2（wrapper） | `gradle/wrapper/gradle-wrapper.properties` |
| Java toolchain | `JavaLanguageVersion.of(21)` | `java_version=21` |
| Minecraft | 1.21.1 | |
| NeoForge | 21.1.228 | |
| Fabric（参考・対象外） | loader 0.18.4 / API 0.116.8+1.21.1 / Loom 1.15-SNAPSHOT | |
| ベースコミット | `55a6c89a468fae1924510365d51f2bf384092aab` | |

**再現手順（JDK 21 の用意）:**

```bash
# システムに JDK 21 が無い場合（JRE のみ入っている環境）
curl -sSL -o jdk21.tar.gz \
  "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse"
mkdir -p ~/logistics-env && tar xzf jdk21.tar.gz -C ~/logistics-env
export JAVA_HOME=~/logistics-env/jdk-21.0.13.1+2
export PATH="$JAVA_HOME/bin:$PATH"

# Gradle 側は toolchain を使うので、JAVA_HOME を JDK 21 に向ければ十分
./gradlew --version   # Launcher JVM: 21.0.13.1 になること
```

> **注意:** `gradle.properties` の `org.gradle.jvmargs=-Xmx1G` は変更しない（上流の設定に従う）。
> WSL2 で `:common:test` を流すと 16 fork が同時に動くため、メモリが厳しい環境では
> `--max-workers=4` などの一時指定を使う。

### A.1 無改造ビルド（NeoForge）

```bash
export JAVA_HOME=~/logistics-env/jdk-21.0.13.1+2 && export PATH="$JAVA_HOME/bin:$PATH"
./gradlew :neoforge:build -x test
```

**結果: BUILD SUCCESSFUL（4 分 54 秒, 17 tasks）**

| 生成物 | サイズ |
|---|---|
| `neoforge/build/libs/logistics-0.0.0-dev.neoforge.jar` | 4.19 MB |
| `neoforge/build/libs/logistics-0.0.0-dev.neoforge-sources.jar` | 2.04 MB |

初回のみ Fabric Loom の remap/decompile が走る（`vineflower:1.10.1`）。2 回目以降はキャッシュされる。
`jarJar` が `configory:0.2.0` を同梱する際に「他の MOD が同じライブラリを同梱すると競合しうる」警告を出す（上流由来）。

### A.2 NeoForge のビルド・実行タスク

`./gradlew :neoforge:tasks --all` で確認した主要タスク:

| タスク | 用途 |
|---|---|
| `:neoforge:build` | `check`（`spotlessCheck` 含む）+ `assemble` |
| `:neoforge:jar` / `:neoforge:jarJar` / `:neoforge:sourcesJar` | 配布物 |
| `:neoforge:runClient` | 開発クライアント |
| `:neoforge:runServer` | 開発サーバ（**ポート 25565**） |
| `:neoforge:runGameTestServer` | GameTest 用サーバ |
| `:neoforge:test` | JUnit（`neoForge.unitTest { enable(); testedMod = mods.logistics }`） |
| `:neoforge:createMinecraftArtifacts` | NFRT による Minecraft 成果物生成 |

**注意（事実）:** ルート `build.gradle` の `gradle.taskGraph.whenReady` が、未修飾の
`./gradlew runClient` / `runServer` が 2 ローダー分スケジュールされると **GradleException で失敗**させる。
必ず `:neoforge:` を付ける。

### A.3 単体テスト

```bash
./gradlew unitTest     # = :common:test + :fabric:test + :neoforge:test
```

**結果（実測）:**

| モジュール | 件数 | 結果 |
|---|---|---|
| `:common:test` | 2,560（1 skipped） | **12 failed** — 後述 |
| `:fabric:test` | 59 | 0 failed |
| `:neoforge:test` | 37 | 0 failed |

**12 件の失敗の分析（重要）:**

- 症状: `initializationError` → `java.lang.NoClassDefFoundError: Could not initialize class net.minecraft.core.registries.BuiltInRegistries`
  → 原因 `java.lang.IllegalArgumentException: Not bootstrapped (called from registry ... [minecraft:game_event])`
- 発生箇所: `MinecraftTestEnvironment.bootstrapMinecraft`（`common/src/test/java/com/logistics/test/MinecraftTestEnvironment.java` L36/L48）
- 原因: `common/build.gradle` の `test { maxParallelForks = availableProcessors.intdiv(2) }`（L112）により
  16 個の JVM が同時に `Bootstrap.bootStrap()` を呼ぶ。`SharedConstants.tryDetectVersion()` と
  `BuiltInRegistries` の静的初期化が競合する。
- 確認: 失敗したクラス群を**個別に再実行するとすべて成功**する。
  ```bash
  ./gradlew :common:test --tests 'com.logistics.pipe.network.*' --tests 'com.logistics.core.lib.network.*' \
                          --tests 'com.logistics.pipe.runtime.*' --tests 'com.logistics.pipe.modules.*'
  # BUILD SUCCESSFUL
  ```
- 判定: **コードの不具合ではなく、並列 fork 下でのブートストラップ競合（Known flakiness）**。
  GateWay のテスト追加でこの数は増えない見込みだが、CI の判定基準として記録する。

**再現用の安定コマンド（Gateway 開発時の推奨）:**

```bash
# ネットワーク系だけ
./gradlew :common:test --tests 'com.logistics.pipe.network.*'
# 単一クラス
./gradlew :common:test --tests 'com.logistics.remote.*'
```

### A.4 GameTest（Feature Test）

```bash
./gradlew :neoforge:runGameTestServer
```

**結果: `========= 363 GAME TESTS COMPLETE IN 13.35 s ======================` / `All 363 required tests passed 🙂` / BUILD SUCCESSFUL（8 分 35 秒）**

- 初回は mixin 初期化に約 8 分を要した（`MixinExtras` の初期化ログ）。2 回目以降はキャッシュで短縮。
- 実行ディレクトリ: `neoforge/runs/gameTestServer/`
- **1.21.1 の注意（`TESTING.md` の記載 + 実機で確認）:**
  - `neoforge.enabledGameTestNamespaces=logistics_gametest` で名前空間を有効化
    （`neoforge/build.gradle` の `gameTestServer` run）。
  - **`--report` は使えない**（1.21.1 の game test server が引数エラーで落ちる）。
    したがって `neoforge/build/test-results/gameTestServer/report.xml` は**生成されない**
    （`TESTING.md` の記載とは異なる。実測でディレクトリ自体が存在しない）。
  - 失敗したテストは**バッチごと無限リトライ**してハングする。進行が止まったら失敗を疑う。
  - ランナーの構造物は 8×8×8 の空気（`neoforge/src/gametest/resources/data/logistics_gametest/structure/empty.nbt`）。
    相対 (0..7) に収める。相対 (0,0,0) は構造物ブロックなので**電源を置かない**。
- Fabric 側（参考）: `./gradlew :fabric:runGameTest`。1.21.1 では deprecated/manual 扱い。

### A.5 テストサーバーの起動方法

| 目的 | コマンド | 備考 |
|---|---|---|
| 開発サーバ（人数確認・手動検証） | `./gradlew :neoforge:runServer` | ポート 25565。`neoforge/runs/server/` |
| GameTest サーバ（自動検証） | `./gradlew :neoforge:runGameTestServer` | 終了コード = 必須テストの失敗数 |
| クライアント（GUI 検証） | `./gradlew :neoforge:runClient` | `neoforge/runs/client/` |

**注意（事実）:** 同一ポート 25565 で 2 つ目のサーバを起動するとバインドに失敗する。
並行作業する場合は `server-port` を変えるか直列化する。

### A.6 Fabric（対象外だが分離度の維持確認）

- `:fabric:test` は 59 件すべて成功（loader contract テスト）。
- `:fabric:remapJar` は **BUILD SUCCESSFUL**（`fabric/build/libs/logistics-dev-fabric.jar` 4.28 MB, 7 秒）。
  これにより `common` の変更が両ローダーでコンパイル可能な状態が維持されていることを確認した。
- 共通コードとローダー依存コードの分離は `./gradlew checkImportBoundaries`
  （ルート `build.gradle` L101）が検証する。`common/src` に `net.fabricmc.*` / `net.neoforged.*` が
  無いことを強制している。**Gateway は `common` に置くのでこの制約に自動的に従う。**

---

## Part B. Gateway のテスト（追加分）

### B.0 テスト層の使い分け（既存 `TESTING.md` 準拠）

| 層 | 置き場所 | Gateway で使うもの |
|---|---|---|
| Unit | `common/src/test/java/com/logistics/remote/` | 転送バッファ、注文対応表、在庫キャッシュ、受入判定（**Minecraft 非依存の純ロジックをここに寄せる**） |
| Feature（GameTest） | `common/src/gametest/java/com/logistics/gametest/remote/` | Hub/Edge の実ブロック設置とアイテム移動 |
| Loader contract | `fabric/src/test`, `neoforge/src/test` | パケット/メニューの登録（実装する場合） |
| Resource contract | `common/src/test/.../resource/contract` | blockstate/model/lang/レシピ（`BlockstateContractTest` 等が自動で拾う） |

**GameTest を追加するときの手順（`TESTING.md` "Adding a new test"）:**
1. `common/src/gametest/.../remote/XxxGameTestBody.java` に `public static void name(GameTestHelper)` を書く。
2. `fabric/src/gametest/.../XxxGameTest.java`（ラッパー。新クラスなら `fabric.mod.json` の `fabric-gametest` に追記）。
3. `neoforge/src/gametest/.../XxxGameTestRegistration.java`
   （`@GameTestHolder("logistics_gametest")` + `@PrefixGameTestTemplate(false)` + `@GameTest(template="empty", batch="<slug>")`）。
4. `./gradlew checkFeatureTestParity` で登録漏れを検出。
5. `./gradlew :neoforge:runGameTestServer` で件数が増えたことを確認。

> **重要:** 新規クラスは必ず `checkFeatureTestParity` に引っかかる形で登録すること。
> ミスは「減っただけ」に見える（`TESTING.md` 記載）。

### B.1 テスト設計の方針（要求仕様の禁止事項を直接検証する）

要求仕様の「意図的に対応しない機能」と「増殖・消失・無限循環の防止」は、**失敗すると
テストとして検出しにくい**種類の防壁である。したがって各禁止事項に 1 件以上の
**ネガティブテスト（〜しないこと）** を割り当てる。

| 禁止事項 | テスト ID |
|---|---|
| Hub/Edge の NetworkGraph 完全統合 | TG-3（`NetworkRegistry.getNetwork` が Hub/Edge で別オブジェクト） |
| Edge の在庫を Hub に公開 | TG-4（Hub の `getAllAvailableItems` に Edge 倉庫の内容が出ない） |
| Edge 間直接ルーティング | TG-5（2 つの Edge が互いの在庫を検索できない） |
| Edge を経由した中継配送 | TG-6（Gateway が他の Gateway を隣接パイプと見なさない） |
| Hub→Edge の未注文配送 | TG-7（注文の無いアイテムが Edge に届かない） |
| Edge を Default Route に使用 | TG-8（Edge Gateway がシンク登録されない） |
| 電力・流体の転送 | TG-9（`TransferEntry` に流体が入らない／`FluidOrderBook` に触らない） |
| 独自チャンクローダー | TG-10（`ChunkTicket` 等が生成されない） |

### B.2 Unit テスト（`common/src/test/java/com/logistics/remote/`）

| ID | 対象 | 検証内容 |
|---|---|---|
| TU-1 | `GatewayTransferBuffer` | enqueue → poll → state 遷移。上限で enqueue が拒否される。**同じ `localId` は二度取り出せない**（増殖防止の核心） |
| TU-2 | `GatewayTransferBuffer` (NBT) | `saveAdditional` → `loadAdditional` の往復で `ItemStack` が完全一致（`ItemStack.CODEC`、`ProviderModule` L271-275 と同じ手法） |
| TU-3 | `RemoteOrderTable` | 同じ `(item, amount)` の二重発行を拒否する（`ALREADY_ORDERED`） |
| TU-4 | `RemoteOrderTable` | `hubOrderId` の差し替え（再投入相当）で、`remoteOrderId` は維持される |
| TU-5 | `HubStockCache` | `available > 0` のみが `stock` に入り、`available == 0`（クラフタ）が混入しない |
| TU-6 | `HubStockCache` | `generation` が単調増加。古い応答の `generation` では上書きされない |
| TU-7 | 受入判定（純関数） | 「容量 0 のときに `insert` が 0 を返す」経路と「部分挿入」経路の両方が、どちらも**アイテムを消さない**（合計数が保存される） |
| TU-8 | ペアリング検証 | 同一 `pairId` に HUB 2 つ / EDGE 2 つ / 同一次元自己ペア → すべて拒否 |
| TU-9 | `deadlineTick` | 期限超過で `LOST` になり、`network.cancelOrder` が呼ばれる（フェイク network で検証） |
| TU-10 | アイテム数の保存 | 転送バッファ内の総アイテム数 + 元在庫 + 送り先在庫の合計が、全遷移で不変（**増殖・消失の総量検証**） |

単体テストの土台には既存の `MinecraftTestEnvironment`（`common/src/test/java/com/logistics/test/`）と
`IWorldView` のスタブ（`PipeNetworkStrayClaimTest.stubWorldView` L113 と同型）を再利用する。

### B.3 Feature テスト（GameTest, `common/src/gametest/.../remote/`）

ゲームテストは 8×8×8 の構造物内で行う。**別次元同士のペアリング**が必要なテストは
GameTest の構造物外に座標を取れないため、次のいずれかを使う:

- **(a) 同一次元・別座標の Hub/Edge でテストする**（ペアリングの検証としては同一次元でも有効）。
- **(b) 既存の `CraftingProcessSatelliteGameTestBody` 等が別次元を扱っていないことを確認の上、
  `context.getLevel().getServer().getLevel(Level.NETHER)` に直接ブロックを置く**。
  これは構造物外操作ゆえ不安定になりうる（`TESTING.md`「Keep a test inside its structure」）。
  → **推奨は (a)。別次元は TU レベル（ペアリング表）で検証する。**

| ID | テスト | 前提（配置） | 検証 |
|---|---|---|---|
| TG-1 | Hub 側にアイテムが実在庫から届く | Hub: chest → provider → hub_gateway / Edge: edge_gateway → requester → chest | `network.getAvailableAmount` が Gateway の在庫を利用できるか、**まず `placeOrder` がどのように配送されるかを観測**（§6 の未解決事項の解消） |
| TG-2 | 満杯時のバックプレッシャー | Edge の受け入れ先 chest を満杯にして注文 | Hub 側の `TransferBuffer` が肥大せず、アイテムが Hub の Default Route か床に出る（**消えない**） |
| TG-3 | 別ネットワークであること | Hub 側 3 本 + Edge 側 3 本 | `NetworkRegistry.getNetwork(level, hubPipe) != getNetwork(level, edgePipe)` |
| TG-4 | Edge 在庫が Hub に漏れない | Edge の Provider にダイヤ、Hub の Provider に鉄 | Hub の `getAllAvailableItems` にダイヤが**現れない** |
| TG-5 | Edge 間の相互検索不可 | Edge A と Edge B を別ペアに | A から B の在庫が見えない（`RemoteStockCache` の照会結果が空） |
| TG-6 | 中継配送不可 | hub_gateway と edge_gateway を隣接させず、間に別 gateway を置く | 間に置いた Gateway は隣接パイプと認識されない |
| TG-7 | 未注文アイテムの Hub→Edge 配送なし | Hub 側で Edge へ注文を出さずにアイテムを流す | Edge の chest にアイテムが増えない |
| TG-8 | Edge がシンクになっていない | `network.findSinkFor(stack)` を全アイテムで呼ぶ | 戻り値が Edge Gateway の位置にならない（`worldView` のスタブで代替可） |
| TG-9 | 電力・流体を運ばない | Hub 側の battery/tank を用意 | Edge 側の `consumeEnergy` が false / 流体パケットが生成されない |
| TG-10 | チャンクローダーなし | 起動後の `Level#getChunkSource` のチケット数（可能な範囲で） | 増加しない |
| TG-11 | チャンクローダー解除→再ロード | `context.getLevel().getChunkSource().getChunk(...)` を解放して再ロード | 状態が NBT から復元され、転送バッファが維持される |
| TG-12 | サーバ再起動相当 | `BlockEntity` の保存/復元を直接呼ぶ（GameTest ではサーバ再起動不可のため、`saveAdditional` → `loadAdditional` で代替） | `hubOrderId` が存在しない場合に在庫へ戻る |
| TG-13 | Gateway 破壊 | Gateway を `setBlock(AIR)` | 周囲のチェスト/床にバッファ内アイテムが**すべて**出る（合計数一致） |
| TG-14 | 逆方向（Edge→Hub 収納） | Edge の chest → provider → edge_gateway → hub_gateway → 物流網 | Hub の物流網にアイテムが入り、`Default Route` のシンクに到達する |
| TG-15 | 中央側のクラフト委譲 | Hub に CraftingModule + 自動クラフタ + 材料 Provider | Edge からの注文で中央がクラフトし、Edge に成品が届く |
| TG-16 | アクセス制御 | GUI 操作を距離外からパケット送信 | `RemoteGatewayPackets` が拒否する |
| TG-17 | 大容量注文の健常性 | 1,000 アイテム注文 | 1 tick あたりの処理が有界（`TransferBuffer` の上限で頭打ち） |

**TG-1 / TG-11 / TG-13 は「まず確認する」テスト**であり、事前の推定が外れていれば設計に戻る。
（`proposed-design.md` §6 の「未解決」と §17 の項目。）

### B.4 性能テスト（実装後の任意）

| ID | 内容 | 計測方法 |
|---|---|---|
| TP-1 | `getAllAvailableItems` のスナップショット取得時間 | 1,000 種・50 万アイテムの偽 `ILogisticsNetwork` で 100 回計測（純 JUnit） |
| TP-2 | `getMissingIngredients` の再帰コスト | 深さ 5・分岐 3 の材料木で計測。**毎 tick 呼ばない設計**（§5）の妥当性確認 |
| TP-3 | 20 tick ごとの在庫転送のサイズ | 1,000 種で ~40 KB か（`DataOutput` のバイト数で計測） |

### B.5 回帰（既存テストへの影響）

| 対象 | 影響 | 確認方法 |
|---|---|---|
| `checkImportBoundaries` | `common/src/main/java/com/logistics/pipe/remote/` がローダー API を import していないこと | `./gradlew checkImportBoundaries` |
| `checkFeatureTestParity` | 新規 GameTest クラスのラッパー登録漏れ | `./gradlew checkFeatureTestParity` |
| `BlockstateContractTest` / `ItemDefinitionContractTest` / `LootTableContractTest` 等 | 新規ブロック/アイテムのリソース欠落 | `./gradlew :common:test --tests 'com.logistics.resource.contract.*'` |
| `spotlessCheck` | 整形 | `./gradlew :common:lint` |
| 既存の network 単体テスト | `pipe/network` を触らないので影響なし | `./gradlew :common:test --tests 'com.logistics.pipe.network.*'` |
| 既存 GameTest 363 件 | 新規ブロック追加による既存テストへの干渉（登録順・構造物の競合） | `./gradlew :neoforge:runGameTestServer` で **363 件が引き続き通る**ことを確認 |

---

## Part C. 完了基準

Phase 0 の完了基準は「機能実装に着手しない」ことなので、次を満たせば良い。

- [x] `:neoforge:build` が Java 21 で成功する。
- [x] `unitTest` の結果を記録し、12 件の失敗が**環境要因**であることを切り分けた。
- [x] `:neoforge:runGameTestServer` が成功し、363 件の GameTest が通る。
- [x] テストサーバの起動手順を文書化した。
- [x] Fabric は対象外だが、`:fabric:remapJar` が成功することを確認（共有コードの分離維持）。

実装フェーズの完了基準は `implementation-roadmap.md` に置く。

---

## Part D. Phase 1・2 の実施結果（追加分）

### D.1 追加した単体テスト

`common/src/test/java/com/logistics/pipe/remote/`

| クラス | 件数 | 主な検証 |
|---|---|---|
| `GatewayTransferBufferTest` | 15 | 所有権移転・二重取り出し不可・容量拒否（非破壊）・合流・宛先分離・NBT 往復（コンポーネント保持）・破損エントリ報告・再ロード時の容量超過 |
| `GatewayPairRegistryTest` | 12 | 1 ペア 1 Hub / 1 Edge・重複拒否・同一次元の非リンク・片側欠落・空 ID・ペア分離・解除で相手も解除・再登録の冪等性・ペア変更で旧枠解放・座標の次元込み往復 |

合計 **27 件、全件成功**。

### D.2 追加した GameTest（NeoForge で実行、Fabric にも同数を登録）

`common/src/gametest/java/com/logistics/gametest/remote/RemoteGatewayGameTestBody.java`

| テスト | 対応する必須検証 |
|---|---|
| `testGatewaysRegisterAndReportRole` | ブロック/エンティティ生成・role の識別・ペア登録 |
| `testHubToEdgeTransferMovesItems` | 通常の双方向転送（Hub→Edge）・送信側バッファが空になる（増殖なし） |
| `testEdgeToHubTransferMovesItems` | 通常の双方向転送（Edge→Hub） |
| `testFullDestinationHoldsItemsThenResumes` | 受信側満杯時の停止・復帰・保持（ドロップしない） |
| `testBrokenGatewayDropsHeldItems` | Gateway 破壊時のアイテム回収 |
| `testTwoPairsDoNotCrossDeliver` | 複数ペア間の誤配送防止 |

### D.3 実行結果

| 検証 | 結果 |
|---|---|
| `:neoforge:runGameTestServer` | **369 / 369 成功**（既存 363 + 追加 6 → 回帰なし） |
| `:common:test --tests com.logistics.pipe.remote.*` | 27 / 27 成功 |
| `:common:test --tests com.logistics.resource.contract.*` | 80 件成功（追加ブロックの loot table / item model / mineable・tool tier を含む） |
| `checkImportBoundaries` | 成功（`ResourceId` 経由の ID 構築に修正済み） |
| `checkFeatureTestParity` | 成功 |
| `:neoforge:build -x test` | 成功（配布 JAR 生成） |
| `unitTest`（全体） | 2,634 件中 13 件失敗。**いずれも並列 fork の `BuiltInRegistries` ブートストラップ競合**で、隔離実行では成功。`CrashReportNotifier` の 2 件は**ベースコミットでも再現**する既存問題 |

### D.4 必須検証との対応

| 必須検証 | 手段 | 状態 |
|---|---|---|
| 通常の双方向転送 | GameTest ×2 | ○ |
| 受信側満杯時の停止・復帰 | GameTest | ○ |
| 部分挿入 | 単体（`handOver` の部分受領・`offer` の段階受領） | ○ |
| 同じアイテムの二重転送防止 | 単体（`take` は 1 回のみ + `owner` 検証） | ○ |
| ItemStack のコンポーネント保持 | 単体（カスタム名付き剣の NBT 往復） | ○ |
| ペア切断・再接続 | 単体（`remove` で相手もリンク解除・再登録） | ○（実サーバ相当は Phase 3 で追加） |
| チャンクアンロード・再ロード | `setRemoved` で解除、`setLevel` で再登録。アイテムは NBT | ○（設計 + 単体。実チャンク操作の GameTest は未実施） |
| 正常なサーバ停止・再起動相当の永続化 | 単体（`save`/`load` 往復） | ○ |
| Gateway 破壊時のアイテム回収 | GameTest | ○ |
| 複数ペア間の誤配送防止 | GameTest + 単体 | ○ |
| Hub と Edge が同じネットワークに接続された場合の循環防止 | 単体（同一次元ペアを本番では非リンク） | ○ |
| 既存 GameTest 363 件の回帰 | 369 件成功 | ○ |
| 追加した GameTest と単体テスト | 上記 | ○ |
| NeoForge 配布用 JAR | `:neoforge:build` | ○ |

### D.5 未実施・制約

- **実チャンクアンロードの GameTest は未作成。** 構造物内でチャンクを落とす操作は
  ランナーを不安定にする（`TESTING.md` 記載）。`setRemoved`/`setLevel` の単体検証で代替した。
- **異次元ペアの GameTest は未作成。** 構造物は 1 次元に閉じるため、次元識別は単体で検証。
- **GUI・在庫検索・注文・自動補充は未実装**（Phase 3 以降）。

---

## Part E. レビュー対応と Phase 3 の検証（追記）

### E.1 追加・更新したテスト

| クラス / ボディ | 件数 | 主な検証 |
|---|---|---|
| `GatewayTransferBufferTest` | 22 | その場減算・二重取り出し不可・部分転送（64+60 中 10）での総量保存・混在スタック・変更通知 |
| `EdgeSendQueueTest` | 12 | 送信キュー上限・部分受領・コンポーネント分離・NBT 往復・読めないタグの保持 |
| `GatewayPairRegistryTest` | 12 | 同一次元の許可・重複拒否・片側欠落・解除・登録の冪等性・次元込み座標 |
| `RemoteGatewayGameTestBody`（GameTest） | 14 | Phase 1/2 の 6 件 + 同一次元リンク・循環・ペア変更拒否・解除・Phase 3 の収納/満杯/複数/送信ポート/循環 |

### E.2 実行結果

| 検証 | 結果 |
|---|---|
| `:neoforge:runGameTestServer` | **377 / 377 成功**（2 回連続） |
| `com.logistics.pipe.remote.*`（単体） | 46 件成功 |
| resource contract / `checkImportBoundaries` / `checkFeatureTestParity` | 成功 |
| `:neoforge:build -x test` | 成功 |

### E.3 レビュー指摘への回帰テスト対応表

| 指摘 | テスト |
|---|---|
| 同一次元・別ネットワーク間の接続許可 | GameTest `testHubToEdgeTransferMovesItems`（専用ネットワークを与え本番経路でリンク） |
| 同一ネットワーク間の転送停止 | GameTest `testSharedNetworkPairDoesNotTransfer` |
| 部分転送でのアイテム消失 | 単体 `partialTransferAcrossTwoEntries_preservesTotal`、`partialTransfers_preserveEveryDistinctStack` |
| ペア変更時の誤配送 | GameTest `testPairChangeIsRefusedWithUndeliveredCargo`、`testUnpairRemovesRegistration` |
| Registry 登録の冪等性 | 単体 `reRegisterIsIdempotent`、`changingPairReleasesOldSlot` |
| 変更通知 | 単体 `everyMutationNotifies`、`refusedMutationDoesNotNotify`、`EdgeSendQueueTest#everyMutationNotifies` |
| 読めない NBT の保持 | 単体 `load_reportsUnreadableEntries`、`EdgeSendQueueTest#load_preservesUnreadableEntries` |
| Edge→Hub→Sink→中央チェスト | GameTest `testEdgeSendReachesCentralChest` |
| 中央満杯時の保持 | GameTest `testCentralStorageFullHoldsItems` |
| 複数アイテム | GameTest `testMultipleStacksReachCentralChest` |
| バッファ満杯時の受入停止 | GameTest `testSendPortAcceptsAndRefusesCorrectly` |
| 無限循環の防止（Phase 3 方向） | GameTest `testLoopedPairDoesNotSendOutward` |

### E.4 実装中に判明した落とし穴（テストで固定済み）

1. **電力が無いと未経路アイテムは破棄される。** `NetworkRouterModule` が `consumeEnergy` に失敗すると
   `RoutePlan.drop()` を返す。Hub 側ネットワークに Power Junction が無いと、投入したアイテムが消える。
2. **Sink は「空きが無くても」選ばれる。** `SinkResolver` は空き優先で探した後、満杯でも
   フォールバックする。投入前に `findSinkWithRoomFor` で確認しないと、到着先で破棄される。
3. **読み込み直後は接続キャッシュが未確定。** 新規パイプは最初の tick まで全方向 NONE を持つため、
   近傍の確定を待ってから操作する（`whenGatewaysReady` によるポーリング）。

### E.5 延期した検証

- 実チャンクアンロード / 再ロード
- 異次元間の実機テスト
