# Remote Gateway v2 Release Candidate（0.1.0-rc7）

Remote Gateway v2 の透過的遠隔物流アクセスを検証するための NeoForge 用リリース候補です。正式リリースではありません。PR #1 は未マージのままです。

## 配布物

| 項目 | 値 |
| --- | --- |
| ファイル名 | `logistics-0.1.0-rc7.jar` |
| リポジトリ内のパス | `neoforge/build/libs/logistics-0.1.0-rc7.jar` |
| 取得用コピー | `~/exp/work/logistics-0.1.0-rc7.jar`、`~/exp/work/rc1-acceptance/distribution/logistics-0.1.0-rc7.jar` |
| SHA-256 | `f1e40f43971395ad7385afe59c812bf562e502261170e1545f81bfd7ecde7bc7` |
| ファイルサイズ | 4,393,680 bytes |
| Minecraft | 1.21.1 |
| NeoForge | 21.1.228 以上 |

## v2 の操作モデル

Edge は倉庫ではなく中央物流網のアクセスポイントです。ペア設定後は、拠点側では通常の Requester / Supplier / Provider / Extractor / Sink を使います。Gateway 固有の注文・自動補充 GUI は通常運用では使いません。Gateway GUI はペア設定、接続状態、バッファ、注文状況、異常時回収のための設定・診断画面です。

詳細な利用方法は `docs/remote-gateway/usage.md` を参照してください。

## RC7 のレシピ

Gateway の機能に見合うクラフトコストへ調整しました。Mekanism 等の追加 MOD への依存はありません。

### Hub Gateway（生成数 ×1）

```
D E D
V C V
D E D
```

- D: ダイヤモンド ×4
- E: エンダーパール ×2
- V: Provider Logistics Pipe ×2
- C: Crafting Logistics Pipe ×1

### Edge Gateway（生成数 ×1）

```
G E G
D Q D
G E G
```

- G: 金ギア（`c:gears/gold`）×4
- E: エンダーパール ×2
- D: ダイヤモンド ×2
- Q: Requester Logistics Pipe ×1

## 検証結果サマリ（NeoForge）

| 検証 | 結果 |
| --- | --- |
| NeoForge GameTest | **450 / 450 を 5 連続成功**（1 回あたり約 15–17 秒） |
| 72,000 tick 加速耐久 | **PASS** — 72,073 tick / 112.3 秒 / 平均 641.78 TPS |
| 20 TPS 通常速度耐久 | **PASS** — 6,024 tick / 301.4 秒 / 平均 19.99 TPS |
| 実サーバー再起動 5 状態 | **全 PASS** |
| 実チャンクアンロード | **全 PASS**（Hub / Edge / 両方 / 繰り返し） |
| `spotlessCheck` / `:neoforge:build` | 成功 |

### 長時間耐久のアイテム収支

72,073 tick 加速耐久（複数 Edge 同時稼働、Supplier 継続補充、中央連鎖クラフト、実在庫+クラフト混合注文、拠点加工と中央出荷、中央在庫使い切り注文、電力断と復旧、配送先満杯と復旧、複数品目同時輸送を含む工場構成）:

| 品目 | 初期+投入 | 終了+取出 | 収支 |
| --- | --- | --- | --- |
| cobblestone | 101,376 | 101,376 | 一致 |
| diamond | 5,760 | 5,760 | 一致 |
| oak chain | log 消費 10,826 = crafting_table 生成 10,826、planks 収支 43,304 = 43,304 | | 一致 |

- `settled=true`（全注文収束、予約残留なし）
- 監視中・終了時とも意図しないドロップなし
- 注文の永久停止・無限再配送なし

20 TPS 通常速度（6,024 tick / 301.4 秒）でも cobblestone 17,344 / diamond 1,152 / oak chain 1,035 ともに収支一致、`settled=true`、ドロップなし。

### 実サーバー再起動試験（通常停止・起動、576 個注文）

| 停止タイミング | 結果 |
| --- | --- |
| Hub 注文受付直後 | PASS — 再起動後 576/576 配送 |
| 中央 Provider 抽出待ち | PASS — 再起動後 576/576 配送 |
| Hub 到着後・Edge 転送前 | PASS — 再起動後 576/576 配送 |
| Edge 到着後・最終配送前 | PASS — 再起動後配送完了 |
| 部分配送中 | PASS — 再起動後配送完了 |

いずれも停止前に対象状態へ実際に到達したことを NBT / 物理在庫で確認してから停止し、再起動後に増殖・消失・重複発注・永久停止・予約残留・意図しないドロップがないことを確認しました。物理総量は全シナリオで厳密に 576/576 でした。

### 追加の再起動・異常終了試験

| 状態 | 結果 |
| --- | --- |
| 中央 Crafter 処理中（crafting_queue 確認後に停止） | PASS — 再起動後 128 個の連鎖クラフト納品完了 |
| Supplier 継続補充中 | PASS — 物理総量 512/512 保存 |
| Edge から中央への出荷中（edge_pipe=32 確認後に停止） | PASS — cobblestone 物理総量 128/128、出荷完了 |
| 異常終了 SIGKILL（save-all flush 後に kill -9） | PASS — diamond 物理総量厳密に 576/576、配送完了、増殖・消失なし |

### 実チャンクアンロード試験（最終 jar）

`execute if loaded` による非侵襲判定で実際のアンロードを確認した上で、再ロード後の復旧を検証しました。

| 条件 | 結果 |
| --- | --- |
| Hub のみアンロード | PASS — 再ロード後 128/128 配送、総量保存 |
| Edge のみアンロード | PASS — 再ロード後 128/128 配送、総量保存 |
| Hub / Edge 両方アンロード | PASS — 再ロード後 128/128 配送、総量保存 |
| Edge アンロード/再ロード 3 回繰り返し | PASS — 各回 128/128 配送 |
| 最終配送先のチャンクのみアンロード | PASS — 配送途中で配送先チャンクのみ実アンロード（Edge はロード維持を確認）。ドロップ・消失なし、再ロード後 128/128 配送完了 |
| 別ディメンション間・輸送中のアンロード | PASS — 貨物が管内を輸送中に Hub（overworld）/ Edge（the_nether）双方のチャンクを実アンロード。ドロップなし、再ロード後 128/128 配送・総量保存 |

Gateway 自身によるチャンク強制ロードは導入していません。なお別ディメンション構成（Supplier は the_nether 側）は耐久試験と GameTest で継続的にカバーされています。

## RC6 からの変更

- Gateway レシピを上記の通り調整（機能・転送速度・電力消費は不変更）。
- 輸送中貨物の安全性修正:
  - routing 未決定の貨物を network power 不足時にドロップせずネットワーク内へ保持。
  - 混雑したパイプ handoff の remainder をドロップせず再注入（backpressure）。
  - 並列 autocraft の replacement ingredient 誤キャンセル防止。
  - cancelled crafting ingredient coverage の順序修正。
  - ingredient 配送で注文の配送先を保持。
  - 完了注文を backing する reservation の解放（ライブセッション内の dispatch 停滞デッドロック修正）。
- Order Monitor（RC6 で追加）を維持。

## 既知の制限・手動確認

- Fabric GameTest の全件成功は今回の受入条件に含めません。共通コード起因の問題は NeoForge 側の GameTest / 実サーバー試験で個別確認しています。
- Order Monitor は RC6 実機でユーザー確認済みです。

## ビルド記録

- ビルドコマンド: `MOD_VERSION=0.1.0-rc7 ./gradlew :neoforge:build -x :common:test`
- ファイルサイズ: 4,393,680 bytes
- SHA-256: `f1e40f43971395ad7385afe59c812bf562e502261170e1545f81bfd7ecde7bc7`

```bash
sha256sum logistics-0.1.0-rc7.jar
```
