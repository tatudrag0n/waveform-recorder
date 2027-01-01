# utAIte WR-25 Windows版

歌唱の録音・編集・ミックス・書き出しを行うutAIte WR-25のWindowsデスクトップ版です
Tauri 2系のシェルにVite + React + TypeScriptのフロントエンドを載せる構成で
Electronは使いません
OSのWebView2を使うためインストーラと実行ファイルは小さく保てます

フロントエンドの詳細仕様と近似点は `FRONTEND-NOTES.md` が正です

## 現在の状態

- Tauriシェル `src-tauri/` とGitHub Actionsワークフロー
  `.github/workflows/desktop.yml` は用意済みです
- フロントエンド `src/` は実装済みです（録音・4トラック・ピッチ編集・
  ハモリ生成・おまかせミックス・書き出し・受け渡し・MCPリモート接続）。
  `npm run build` と単体テストの通過、画面撮影を確認済みです
- v0.2.0で「歌ってみたを作る」一気通貫フロー（伴奏→録音→ワンタップ仕上げ→
  動画→投稿準備）を追加しました。立ち絵（口パク差分・音量連動リップシンク・
  ビート揺れ）、動画スタイル6種、歌詞字幕の自動タイミング、サムネイルと
  投稿文のセット保存に対応します。使い方は `FRONTEND-NOTES.md` を参照してください
- Windows実機でのビルドと動作確認はまだ行っていません
  exe生成はGitHub Actionsの初回実行で検証します

## バージョンと識別子

- Windows版のバージョンは `0.2.0` です
  Android版 `v2.12.0` とは別系統で番号を共有しません
  機能の対応関係はバージョン番号では判断できません
- アプリ識別子は `com.mct.utaite` です
  Android版の `com.mct.waverec` は旧名称由来のため引き継ぎません
  デスクトップ版はインストール先とアプリデータの置き場所を
  独立した製品として管理し将来Tauriでモバイル版を作る場合も
  同じ識別子を使い回せるように製品名ベースにしています
- 実行ファイル名は `utaite-wr25.exe` です
  表示名は `utAIte WR-25` です

## 構成

```
desktop/
  package.json          フロントエンド担当が用意
  src/                  フロントエンド担当が実装
  dist/                 vite buildの出力
  src-tauri/
    Cargo.toml
    tauri.conf.json
    capabilities/default.json
    src/main.rs
    src/lib.rs
    icons/              生成済みアイコンと生成スクリプト
```

前提とするフロントエンド側の設定は次のとおりです

- `package.json` のスクリプトは `"dev": "vite"` と
  `"build": "tsc --noEmit && vite build"` です
- 開発サーバーは `http://localhost:5173` で
  ビルド出力は `desktop/dist` です
- `package-lock.json` がコミットされている必要があります
  Actionsの `npm ci` とnpmキャッシュがロックファイル前提のためです
- `@tauri-apps/cli` は現時点でdevDependenciesにありません
  Actionsでは実行時にだけ `--no-save` で入れて補っています
  フロントエンド側でdevDependenciesと `tauri` スクリプトを
  追加したらワークフローの補完ステップは削除できます
- ダイアログとファイル操作とリレー接続を使う画面は
  `@tauri-apps/plugin-dialog` と `@tauri-apps/plugin-fs` と
  `@tauri-apps/plugin-websocket` を使います
- `desktop/.gitignore` で `node_modules/` と `dist/` を除外してください
  `src-tauri/.gitignore` は用意済みです

## 権限の範囲

プラグインは `dialog` と `fs` と `websocket` の3つです
`websocket` はMCPリレー接続用です
ブラウザのWebSocket APIはリレーが要求する
`Authorization` ヘッダーを付けられないため
Rust側クライアントであるこのプラグインが必要です
Rust側のカスタムコマンドはありません
`opener` は現時点で外部URLやフォルダを開く要件が確定していないため
入れていません
必要になった時点で理由と一緒に `Cargo.toml` とcapabilitiesへ追加します

`src-tauri/capabilities/default.json` の権限は最小限です

- `core:default` と `dialog:default` を許可します
- `fs` は読み取りと書き込みと存在確認とメタデータ取得だけを許可します
- 静的な `fs` スコープは与えていません
  ユーザーがネイティブダイアログで選んだパスだけが
  実行時にスコープへ追加される形です
  画面側のコードから任意のパスは読めません
- アプリデータフォルダへプロジェクトを自動保存するような要件が出た場合は
  `fs:default` の追加やスコープ許可リストの追加が必要です
  その際は対象フォルダを限定してこの文書にも理由を残してください
- `websocket:allow-connect` と `websocket:allow-send` は
  リレー接続と送信の許可です
  切断はCloseフレームの送信として実装されるため
  専用の許可は存在しません
  このプラグインには接続先URLを限定するスコープがありません
  接続先はフロントエンド側で
  `wss://utaite.mct-official.com` に固定され
  ユーザーがリモート接続を有効化したときだけ接続します
- マイクは `src/lib.rs` の `on_permission_request` で
  `Microphone` だけを許可しています
  録音はユーザーの明示操作でだけ始まるため
  WebView2の権限プロンプトには委ねません
  環境によってはプロンプトが出ずに拒否される報告があるためです
  Windowsのプライバシー設定でマイクアクセスが切れている場合は
  OS側で止まります
  カメラなど他の権限はプラットフォーム既定の流れのままです

CSPは自前リソースとMCPリレー `utaite.mct-official.com` への
HTTPSとWSS接続だけを許可しています
外部フォントや外部APIを読み込む場合は `tauri.conf.json` の
`app.security.csp` の見直しが必要です

## ローカル開発

Windowsでの開発には次が必要です

- Node.js LTS
- Rust stableとMSVCツールチェーン
- Visual Studio Build ToolsのC++ワークロード
- Microsoft Edge WebView2ランタイム
  現在のWindows 10と11には標準で入っています

```powershell
cd desktop
npm install
npm run tauri dev
```

`npm run tauri` はフロントエンド担当が
`"tauri": "tauri"` スクリプトを用意する前提です
スクリプトが無い場合は `npx tauri dev` を使ってください
開発時は `beforeDevCommand` の `npm run dev` が起動し
`http://localhost:5173` をウィンドウに表示します

リリースビルドは次のコマンドです

```powershell
cd desktop
npm run tauri build -- --bundles nsis
```

生成物は `src-tauri/target/release/` 以下に出ます

- NSISインストーラは `bundle/nsis/` 以下の `-setup.exe` です
- ポータブル版は単体バイナリ `utaite-wr25.exe` です

## GitHub Actionsでexeを生成する

ワークフローはリポジトリ直下の `.github/workflows/desktop.yml` です
`windows-latest` の標準ランナーでNode LTSとRust stableを用意し
`npm ci` の後に公式 `tauri-apps/tauri-action` でビルドします
npmキャッシュとRustキャッシュを設定しています
課金が発生する大型ランナーや有料サービスは使っていません
公開リポジトリでは標準ランナーは無料で
非公開リポジトリでもアカウントの無料枠の範囲で動きます
非公開の場合は無料枠を超えると課金され得るため
繰り返し実行する前にActionsの使用量を確認してください

手動で生成する手順は次のとおりです

1. GitHubのリポジトリでActionsタブを開きます
2. `Desktop (Windows)` ワークフローを選びます
3. `Run workflow` で実行します
4. 完了後に実行ページのArtifactsから
   `utaite-wr25-windows-x64` をダウンロードします
   中身はNSISインストーラとポータブルexeの2点です
   Artifactの保持期間は30日です

タグでリリースする手順は次のとおりです

```bash
git tag desktop-v0.1.0
git push origin desktop-v0.1.0
```

`desktop-v*` タグのpushで同じビルドが走り
完了後に同名のGitHub Releaseへインストーラとポータブルexeが添付されます
Releaseが既にある場合は同名ファイルを上書き添付します
タグ名と `tauri.conf.json` の `version` は自動では同期しません
タグを打つ前に `tauri.conf.json` と `Cargo.toml` の
バージョンを揃えてください

## exeの入手と実行

- 通常はNSISインストーラ `utaite-wr25_<version>_x64-setup.exe` を使います
  ユーザー単位のインストールで管理者権限は不要です
- インストールしたくない場合は
  ポータブル版 `utaite-wr25_<version>_x64-portable.exe` を
  そのまま実行できます
- どちらもWebView2ランタイムが必要です
  入っていない環境ではインストーラが取得を促します
- 現時点ではコード署名をしていないため
  初回実行時にWindows SmartScreenの警告が出る場合があります
  詳細情報から実行を選ぶと起動できます

## Android版との関係

- Android版が正でWindows版は別系統の実装です
  録音と編集とミックスと書き出しという役割は同じ想定ですが
- プロジェクトの受け渡しは既存の受け渡し形式を使います
  `project.json` と `tracks/*.wav` を含むzipで
  仕様はリポジトリ直下の `PROJECT-FORMAT.md` が正です
  HanautAIとの往復も同じ形式です
  Windows版でも読み書きに対応しています
- MCPリレーはAndroid版と同じ
  `utaite.mct-official.com` を共用します
  フロントエンド側にリレー接続の実装があり
  シェル側は `websocket` プラグインの登録で対応しています
  CSPでもこのドメインへの接続だけを許可しています
  接続IDとトークンの扱いはフロントエンド実装が正です
  仕様の正はリポジトリ直下の `MCP.md` です
  Windows実機での接続確認はまだ行っていません

## アイコン

琥珀色のエフェクター筐体に、ヘッドホンの横顔シルエットと
コンデンサーマイクを置いたアイコンです。Android版と共通で、文字は入れていません
原画はリポジトリ直下の `assets/app-icon-source.png` で、
生成スクリプトは `src-tauri/icons/generate_icons.py` です。
desktop用アイコン、favicon、Androidの適応アイコン前景と
モノクロームレイヤーをまとめて再生成します

```bash
python3 src-tauri/icons/generate_icons.py
```

`32x32.png` と `128x128.png` と `128x128@2x.png` と
複数サイズ入りの `icon.ico` と `icon.icns` を再生成します
Pillowが必要です

## 既知の制限

- Windows x64のみです
  ARM64とmacOSとLinux向けのビルドは用意していません
- コード署名と自動アップデートはありません
  更新は新しいインストーラの再実行で行います
- MSIインストーラは作りません
  配布はNSISとポータブルの2形式です
- ファイルアクセスはダイアログで選んだパスだけです
  フォルダを丸ごと監視したり任意の場所へ自動保存したりはできません
- ウィンドウは既定1280x800で最小900x600です
  それより小さい画面での表示は想定していません
- フロントエンド未完成の間はexeを生成できても
  アプリとしての機能は揃いません
- WebView2実機でのマイク録音とリレー実接続は未検証です
  初回exe生成後に実機で確認してください
