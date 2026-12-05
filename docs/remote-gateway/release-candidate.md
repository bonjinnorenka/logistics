# Remote Gateway v2 Release Candidate（0.1.0-rc4）

Remote Gateway v2 の透過的遠隔物流アクセスを検証するための NeoForge 用リリース候補です。正式リリースではありません。PR #1 は未マージのままです。

## 配布物

| 項目 | 値 |
| --- | --- |
| ファイル名 | `logistics-0.1.0-rc4.jar` |
| リポジトリ内のパス | `neoforge/build/libs/logistics-0.1.0-rc4.jar` |
| 取得用コピー | `~/exp/work/logistics-0.1.0-rc4.jar`、`~/exp/work/rc1-acceptance/distribution/logistics-0.1.0-rc4.jar` |
| SHA-256 | `07d9e364e30beef30fa5fa755665c9323d08a35a4c43e63f4d4b0a1b7a0c356e` |
| Minecraft | 1.21.1 |
| NeoForge | 21.1.228 以上 |

## v2 の操作モデル

Edge は倉庫ではなく中央物流網のアクセスポイントです。ペア設定後は、拠点側では通常の Requester / Supplier / Provider / Extractor / Sink を使います。Gateway 固有の注文・自動補充 GUI は通常運用では使いません。Gateway GUI はペア設定、接続状態、バッファ、注文状況、異常時回収のための設定・診断画面です。

詳細な利用方法は `docs/remote-gateway/usage.md` を参照してください。

## 検証結果

| 検証 | 結果 |
| --- | --- |
| NeoForge GameTest | 439 / 439 成功 |
| NeoForge unit tests | 成功 |
| Fabric / NeoForge GameTest sources | コンパイル成功 |
| `spotlessCheck` | 成功 |
| `:neoforge:build` | 成功 |

透過経路の GameTest は、通常 Requester からの 64 個注文、Supplier 維持・継続消費、中央 Crafter、ローカル Provider 優先、Extractor からの中央出荷、ローカル Sink 優先、配送先満杯時の安全な再試行、中央受入満杯・電力不足時の backpressure、複数 Edge 同時注文、別ディメンション Requester への配送を含みます。

## 既知の制限・手動確認

- 完全なサーバー再起動を跨ぐ物流ネットワーク注文帳簿の永続化は、上流物流コア側の残存制限です。Remote Gateway 側の forwarding queue、配送 ID、貨物マーカー、バッファは永続化し、再起動後は増殖より回収可能性を優先します。
- 実クライアントでの GUI 描画・操作、実チャンクアンロード長時間運用、Mekanism 併用は手動受入が必要です。
- 上流物流コア既存の多段クラフト制約は Gateway 固有回帰ではありません。

## ビルド記録

- ビルドコマンド: `MOD_VERSION=0.1.0-rc4 ./gradlew :neoforge:build -x :common:test`
- ファイルサイズ: 4,361,569 bytes
- SHA-256: `07d9e364e30beef30fa5fa755665c9323d08a35a4c43e63f4d4b0a1b7a0c356e`

```bash
sha256sum logistics-0.1.0-rc4.jar
```
