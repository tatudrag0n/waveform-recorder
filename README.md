# utAIte WR-25

Androidスマホで歌唱の録音・編集・ミックス・書き出しができるアプリです。
最大4トラックの重ね録り、音符単位のピッチ編集、ハモリ生成、リアルタイム
ミックス、マスタリング、波形動画の書き出しまでを1つのアプリで完結します。

v2.12.0からは、ChatGPTやClaude CodeなどのAIエージェントから
MCP（Model Context Protocol）経由で編集・ミックス・書き出しを操作できる
**リモート接続**に対応しました。アカウント登録は不要です。
アプリでリモート接続を有効化して、接続用プロンプトをコピーして
AIに貼るだけで接続できます。

> utAIte WR-25 is a native Android singing recorder/editor/mixer
> (pure Java, zero external dependencies, no ads, no account).
> Since v2.12.0 it can be driven remotely by AI agents over MCP:
> enable remote connection in the app, copy the connection
> prompt, and paste it into ChatGPT / Claude Code / Cursor.

## Windows版

Windows向けデスクトップ版（Tauri製、Electron不使用）もあります。
録音・ピッチ編集・ハモリ・おまかせミックス・書き出し・受け渡しzip・
MCPリモート接続まで、Android版とほぼ同等の機能をPCで使えます。

入手方法: [Releases](https://github.com/tatudrag0n/waveform-recorder/releases/tag/desktop-v0.1.1)
から `utaite-wr25_0.1.1_x64-setup.exe`（インストーラ）または
`utaite-wr25_0.1.1_x64-portable.exe`（インストール不要の単体exe）を
ダウンロードしてください。Microsoft Edge WebView2ランタイムが必要です
（現行のWindows 10/11には標準搭載）。

バイナリはコード署名されていないため、初回実行時にWindows SmartScreenの
警告が表示される場合があります。「詳細情報」→「実行」で起動できます。

## 何ができるか

- **録音**: 最大4トラック、カウントイン付き重ね録り、パンチイン、
  ループ録音（テイク/コンピング）。48kHzモノラルPCM16。
  既存の音声ファイルの取り込みもできます（伴奏など）
- **編集**: 音符単位のピッチ補正（Flex-Tuneで自然さを調整、原音保持）、
  タイミング編集、ガイドレーンへの自動整列、ノイズ除去、
  ブレス・歯擦音のクリーンアップ、ハモリ生成
  （上下3度/5度、4声、オクターブ、コーラス、コード指定）
- **ミックス**: 再生しながら止まらずに調整できるリアルタイムミキシング。
  音量・パン・3バンドEQ・コンプ・ディエッサー・サチュレーション・
  ダブラー・リバーブ/ディレイ、オートメーション、おまかせミックス、
  目標LUFSやリファレンス曲へのマスタリング
- **書き出し**: 波形/トラック動画（MP4/WebM、9:16・1:1・16:9）、
  音声（WAV/M4A/FLAC/MP3、ラウドネス正規化）、ステム一括zip、
  MIDI、HanautAIとの受け渡しzip
- **プロジェクト**: 自動保存、ライブラリ（検索・並び替え・複製・
  名前変更）、テーマ変更（アプリUIと書き出し動画の両方に反映）

鼻歌からの作曲ツールHanautAIとは統合せず役割分担し、受け渡し形式
（[PROJECT-FORMAT.md](PROJECT-FORMAT.md)）でプロジェクトを往復できます。

## 使い方

1. ●ボタンで録音開始（初回はマイク権限を許可）→歌う→■で停止。
   または「音声を取り込む」で既存ファイルを選択。
   どちらもトラックとして追加されます
2. もう一度●を押すと、既存トラックを聴きながら重ね録りできます
   （ヘッドホン推奨）
3. トラックを選んで音量・パン・EQ・コンプ・リバーブを調整。
   ▶再生しながら調整しても途切れません。調整内容は自動保存されます
4. 開始/終了スライダーでトリミングし、タイトル（曲名）を入力
5. テーマ・動画サイズ・動画形式を選んで書き出し。
   動画は Movies/utAIte、音声は Music/utAIte に保存されます

## MCP接続（AIエージェント連携）

編集・ミックス・書き出しをAIエージェントに任せられます。
接続方法は2つあります。どちらも既定はOFFで、録音開始と削除は
MCPからできません（録音は本人がアプリで開始します）。

### リモート接続（主・どこからでも）

アカウント登録・ポート開放・同一ネットワークは不要です。

1. 設定 → MCPタブで「リモート接続を有効にする」をON
   （接続IDとトークンは自動発行されます）
2. 「接続用プロンプトをコピー」を押す
3. ChatGPT / Claudeなどにそのまま貼る

接続URLは `https://utaite.mct-official.com/mcp/<接続ID>/<トークン>`
の形で、トークンが含まれているため貼るだけで接続できます。
**URLを知る人は誰でも接続できるので、第三者に共有しないでください。**
漏れた場合は「接続URL再生成」で旧URLが即座に無効になります。

- **ChatGPT**: 開発者モードを有効化→設定→コネクタ→
  カスタムコネクタ追加→接続URLを貼り付け
  （2026年末時点の一般的手順。ChatGPT側の変更で変わることがあります）
- **Claude Code / Cursor**: 接続用プロンプトを貼るか、
  「接続情報をコピー」の設定JSONを貼ってください。
  ヘッダー認証形式（URL `https://utaite.mct-official.com/mcp/<接続ID>` +
  `Authorization: Bearer <トークン>`）も使えます

スマホはリレーへ外向きにWebSocket接続を張るだけなので、
自宅のネットワーク設定は不要です。接続中は常駐通知が出て、
通知の「停止」でリモートもLANも両方止まります。

### LAN接続（副・同じネットワーク内）

同じWi-Fi内やTailscale経由で直接接続する従来方式です。
設定 → MCPタブで「LAN接続」をONにし、画面の6桁ペアリングコードを
AIに伝えるか、接続用プロンプトに含まれるLAN URLを使ってください。
リレーを経由しないため、大きいデータの受け渡しはこちらが向いています。
詳細は [MCP.md](MCP.md) を参照してください。

### 使えるツール（14件）

`get_status`、`list_projects`、`list_tracks`、`get_track_analysis`、
`auto_mix`、`pitch_correct`、`create_harmony_voices`、
`set_track_mixer`、`export_audio`、`export_stems`、
`export_midi_notes`、`export_handoff`、`import_handoff`、
`render_video`。リモートでもLANでも同じツールが使えます。

## プライバシー

- リモート接続でリレーを通るのは、JSON-RPCの内容と、
  受け渡し（`export_handoff` / `import_handoff`）時の音声データです
- 内容は保存・ログされません。リレー側に保持されるのは
  接続IDとトークンハッシュのみです
- トークン入りURLを共有しないでください。再生成すれば旧URLは
  即座に無効になります
- LAN接続は端末同士の直接通信で、リレーを経由しません
- MCP接続を有効にしない限り、アプリは通信しません

詳細は [relay/PRIVACY.md](relay/PRIVACY.md) を参照してください。

## 既知の制限

- 録音開始と、プロジェクト/トラックの削除はMCPからできません
- リレー経由は1リクエスト16MiBまでです（base64で音声データ
  約12MB分）。大きい受け渡しはLAN接続を使うか、分割してください
- リレーは無料枠で運用しており、約5万リクエスト/日が目安です。
  無料枠を超えた日は、その日リレーが止まることがあります
  （LAN接続は影響を受けません）
- リモート接続中はスマホの通信と常駐サービスが必要です。
  Androidの制限で、dataSync型の常駐サービスは24時間に最大6時間までです。
  制限に達すると自動で停止し、理由が画面に表示されます
- 書き出し形式（FLAC/MP3/WebMなど）は端末のエンコーダに依存します
- 対応OSはAndroid 8.0（API 26）以降です

## ビルド

```sh
./gradlew assembleDebug
```

- 必要なもの: JDK 17、Android SDK（compileSdk 35、minSdk 26）
- 署名設定が無い状態でもビルドできます。その場合、debugビルドは
  標準のデバッグ鍵で署名され、releaseビルドは未署名で生成されます
- 自分の鍵で署名したい場合は `signing/keystore.properties` を
  作成してください（`storeFile` / `storePassword` / `keyAlias` /
  `keyPassword` の4項目。このファイルと鍵ファイルは `.gitignore`
  済みです。コミットしないでください）
- メンテナ用ビルド `./build.sh` は署名鍵が無いと失敗し、ビルド後に
  apksigner で signer SHA-256 を照合します

## テスト

```sh
./tests/run.sh
```

DSP・プロジェクト保存・受け渡し形式・MCPプロトコル・リレー接続
（モックリレーとの往復）をデスクトップJVMで検証します。
録音・書き出しの実機確認は端末が必要です。

## ライセンス

[MIT License](LICENSE)
