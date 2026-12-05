# Remote Gateway v2 Release Candidate（0.1.0-rc5）

Remote Gateway v2 の透過的遠隔物流アクセスを検証するための NeoForge 用リリース候補です。正式リリースではありません。PR #1 は未マージのままです。

## 配布物

| 項目 | 値 |
| --- | --- |
| ファイル名 | `logistics-0.1.0-rc5.jar` |
| リポジトリ内のパス | `neoforge/build/libs/logistics-0.1.0-rc5.jar` |
| 取得用コピー | `~/exp/work/logistics-0.1.0-rc5.jar`、`~/exp/work/rc1-acceptance/distribution/logistics-0.1.0-rc5.jar` |
| SHA-256 | `7de17f40f4162b202f0b8823c330bc4434982184d9520c727bc9d42e9a6ab3de` |
| Minecraft | 1.21.1 |
| NeoForge | 21.1.228 以上 |

## v2 の操作モデル

Edge は倉庫ではなく中央物流網のアクセスポイントです。ペア設定後は、拠点側では通常の Requester / Supplier / Provider / Extractor / Sink を使います。Gateway 固有の注文・自動補充 GUI は通常運用では使いません。Gateway GUI はペア設定、接続状態、バッファ、注文状況、異常時回収のための設定・診断画面です。

詳細な利用方法は `docs/remote-gateway/usage.md` を参照してください。

## 検証結果

| 検証 | 結果 |
| --- | --- |
| NeoForge GameTest | 440 / 440 成功 |
| NeoForge unit tests | 成功 |
| Fabric / NeoForge GameTest sources | コンパイル成功 |
| `spotlessCheck` | 成功 |
| `:neoforge:build` | 成功 |

透過経路の GameTest は、通常 Requester からの 64 個注文、Supplier 維持・継続消費、中央 Crafter、ローカル Provider 優先、Extractor からの中央出荷、ローカル Sink 優先、配送先満杯時の安全な再試行、中央受入満杯・電力不足時の backpressure、複数 Edge 同時注文、別ディメンション Requester への配送、サーバー再起動相当後の注文・貨物保存を含みます。

## 既知の制限・手動確認

- サーバー再起動については、Gateway 経由注文の dispatched/queued 残量を元の注文 ID で復元し、GameTest で貨物の二重発注・消失がないことを確認しました。なお物流ネットワーク全体の任意注文を永続化する上流コア全体の一般機構ではなく、Remote Gateway の注文経路を対象にした復元です。
- 実クライアントでの GUI 描画・操作、実チャンクアンロード長時間運用、Mekanism 併用は手動受入が必要です。
- 上流物流コア既存の多段クラフト制約は Gateway 固有回帰ではありません。

## ビルド記録

- ビルドコマンド: `MOD_VERSION=0.1.0-rc5 ./gradlew :neoforge:build -x :common:test`
- ファイルサイズ: 4,367,266 bytes
- SHA-256: `7de17f40f4162b202f0b8823c330bc4434982184d9520c727bc9d42e9a6ab3de`

```bash
sha256sum logistics-0.1.0-rc5.jar
```
