# スクリーンショット選定リスト（紹介ページ用素材）

desktop v0.2.2 時点の画面で撮り直した候補です。
パスはリポジトリルートからの相対パスです。

デモ画像に特定の人物は使いません。立ち絵枠のデモ素材は、人物を描かない
抽象モチーフ（コンデンサーマイク＋ポップガード＋ヘッドホン＋波形リング）です。
開発者本人の姿・アイコン・キャラクターをデモや紹介画像に入れないでください。

## 使う順番の案（紹介ページの上から）

| 順 | ファイル | 見せたいこと |
| --- | --- | --- |
| 1 | `desktop/screenshots/v021-character-9x16-1280.png` | 縦型のモチーフ＋歌詞。完成形を最初に見せる |
| 2 | `desktop/screenshots/v022-detail-sing-1280.png` | 伴奏と歌詞を入れて録音する入口 |
| 3 | `desktop/screenshots/v021-detail-finish-1280.png` | 仕上げボタンの画面 |
| 4 | `desktop/screenshots/v021-step4-800.png` | 動画デザインとプレビュー（狭い幅でも崩れないこと） |
| 5 | `desktop/screenshots/v021-step5-1280.png` | 投稿セット（動画・サムネイル・投稿文） |

## デザイン6種の見本

紹介ページで6種を並べる場合は、同じサイズで揃えたこの組を使います。

- 立ち絵＋歌詞: `desktop/screenshots/v021-character-9x16-1280.png`
- 波形＋歌詞: `desktop/screenshots/v021-waveform-9x16-1280.png`
- トラック映像: `desktop/screenshots/v021-tracks-9x16-1280.png`
- カラオケ字幕: `desktop/screenshots/v021-karaoke-9x16-1280.png`
- シンプル歌詞: `desktop/screenshots/v021-lyrics-9x16-1280.png`
- ジャケット風: `desktop/screenshots/v021-jacket-9x16-1280.png`

横型（16:9）と正方形（1:1）の組も同じフォルダにあります
（`v021-*-16x9-1280.png` / `v021-*-1x1-1280.png`）。

## 書き出し結果の見本

- `desktop/screenshots/v021-export-frame-2s.png`
- `desktop/screenshots/v021-export-frame-9s.png`

書き出しと同一の描画でプレビューキャンバスから取り出した、
2秒時点と9秒時点のフレーム（720×1280）です。
「プレビューどおりに出る」ことの証拠として使えます。

## 細かい編集を見せる場合

- スタジオ画面: `desktop/screenshots/studio-demo-1280.png`
- 音程編集: `desktop/screenshots/pitch-editor-1280.png`
- 書き出し: `desktop/screenshots/export-panel-1280.png`
- AI接続の設定: `desktop/screenshots/settings-mcp-1280.png`
  （MCPは後半に小さく置く方針なので、使うなら最後。
  接続URLのトークン部分は伏せて撮影しています）

## Android版の撮影について

Android版の現行画面のスクリーンショットは、リポジトリ内にありません。
`docs/ui-eval-v23/` の5枚（`v23-1-record.png` など）は旧版の評価用で、
歌ってみたフロー追加前の画面のため、紹介には使えません。

紹介ページと将来のPlayストア掲載には、Android実機で次を撮る必要があります。

- 歌ってみたフロー各ステップ（伴奏、録音、仕上げ、動画、投稿）
- 縦型動画のプレビュー
- スタジオ画面

## 選定の注意

- デモ画像に特定の人物を使わない。立ち絵枠は抽象モチーフか、
  権利上問題のない素材だけを使う
- 歌詞が写っている画像は、権利上問題のない素材のものだけ使う
- バージョンが上がって画面が変わったら、このリストの画像も差し替える
- ストア掲載用は各ストアの指定サイズに合わせて切り出す
- 接続URLやトークンが写る画面は、伏せてから使う
