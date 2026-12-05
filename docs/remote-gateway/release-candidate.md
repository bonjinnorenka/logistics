# Remote Gateway v2 Release Candidate（0.1.0-rc6）

Remote Gateway v2 の透過的遠隔物流アクセスを検証するための NeoForge 用リリース候補です。正式リリースではありません。PR #1 は未マージのままです。

## 配布物

| 項目 | 値 |
| --- | --- |
| ファイル名 | `logistics-0.1.0-rc6.jar` |
| リポジトリ内のパス | `neoforge/build/libs/logistics-0.1.0-rc6.jar` |
| 取得用コピー | `~/exp/work/logistics-0.1.0-rc6.jar`、`~/exp/work/rc1-acceptance/distribution/logistics-0.1.0-rc6.jar` |
| SHA-256 | `f6c0b947740fb744e1e85d4c4069f7264fc53799d374d04d397dbdb67d1f9f2a` |
| Minecraft | 1.21.1 |
| NeoForge | 21.1.228 以上 |

## v2 の操作モデル

Edge は倉庫ではなく中央物流網のアクセスポイントです。ペア設定後は、拠点側では通常の Requester / Supplier / Provider / Extractor / Sink を使います。Gateway 固有の注文・自動補充 GUI は通常運用では使いません。Gateway GUI はペア設定、接続状態、バッファ、注文状況、異常時回収のための設定・診断画面です。

詳細な利用方法は `docs/remote-gateway/usage.md` を参照してください。

## 検証結果

| 検証 | 結果 |
| --- | --- |
| NeoForge GameTest | 446 / 446 成功 |
| NeoForge unit tests | 成功 |
| Fabric / NeoForge GameTest sources | コンパイル成功 |
| `spotlessCheck` | 成功 |
| `:neoforge:build` | 成功 |

透過経路の GameTest は、通常 Requester からの 64 個注文、Supplier 維持・継続消費、中央 Crafter、ローカル Provider 優先、Extractor からの中央出荷、ローカル Sink 優先、配送先満杯時の安全な再試行、中央受入満杯・電力不足時の backpressure、複数 Edge 同時注文、別ディメンション Requester への配送、サーバー再起動相当後の注文・貨物保存を含みます。

## Mekanism 実サーバー確認（A17）

RC5 サーバーに Mekanism 10.7.19.85 / Mekanism Generators 10.7.19.85 を併用し、通常の Supplier Pipe と Item Extractor Pipe で Crusher を運用しました。

- Supplier が供給チェストの丸石を Crusher の入力スロットへ 16 個維持
- Crusher が通電・稼働し、丸石を砂利へ加工
- Item Extractor が Crusher の出力スロットから砂利を排出し、出力チェストへ配送
- 継続運転後の内訳は供給チェスト 33、Crusher 入力 16、出力チェスト 15 で、初期投入 64 個と一致
- 丸石・砂利のワールドドロップはなく、サーバーログに関連エラーなし

Mekanism 側では機械の side configuration が必要です。試験では北向き Crusher の西面を入力、東面を出力に設定しました。これは Gateway 固有の制限ではなく、Mekanism 機械通常の設定です。

## RC6 の追加内容

- P1-A/P1-B の修正に加え、読み取り専用の Order Monitor を追加しました。物流パイプへ右クリックすると、そのネットワークの注文数量、配送済み数量、未配送数量、予約、輸送中数量、材料不足、遠隔注文の Hub/Edge バッファ状況を同期表示します。
- 満杯配送先で拒否された遠隔貨物について、一時的な経路欠落時に注文を放棄せず Edge 側 custody へ戻す回復経路を強化しました。Edge に既に到着済みの中央由来品は、再発行された同一品注文で重複発注せず再利用します。
- Fabric GameTest は 449 件中 448 件まで確認できた実行もありますが、最終実行では remote-gateway 系のタイミング依存テストが残っています。NeoForge 446/446 は成功しています。Fabric の flaky/残存不良は未解決の既知制限として明示し、成功とは報告しません。
- Order Monitor の実クライアント GUI 目視確認は未実施です。テクスチャは 16x16 PNG として生成済みです。

## 既知の制限・手動確認

- サーバー再起動については、Gateway 経由注文の dispatched/queued 残量を元の注文 ID で復元し、GameTest で貨物の二重発注・消失がないことを確認しました。なお物流ネットワーク全体の任意注文を永続化する上流コア全体の一般機構ではなく、Remote Gateway の注文経路を対象にした復元です。
- 素手で既存パイプ GUI を開ける仕様は GameTest で確認済みですが、v2 最終画面の実クライアント描画・操作と、実チャンクアンロード長時間運用は手動受入が必要です。
- 上流物流コア既存の多段クラフト制約は Gateway 固有回帰ではありません。

## ビルド記録

- ビルドコマンド: `MOD_VERSION=0.1.0-rc6 ./gradlew :neoforge:build -x :common:test`
- ファイルサイズ: 4,392,204 bytes
- SHA-256: `f6c0b947740fb744e1e85d4c4069f7264fc53799d374d04d397dbdb67d1f9f2a`

```bash
sha256sum logistics-0.1.0-rc6.jar
```
