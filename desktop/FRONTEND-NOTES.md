# utAIte WR-25 Windows版 フロントエンド覚書

Vite + React + TypeScript。`src-tauri/` と `.github/` は別担当（このフロントは触っていない）。
開発: `npm install` → `npm run dev`（5173固定）。検証: `npm run build`（tsc+vite）、`npm test`（vitest）。

## 構成

- `src/dsp/ src/audio/ src/handoff/ src/types/` — HanautAIからコピーしたDSP資産（相対import維持のため階層ごと）。
  pitchAnalysis / psola / harmony / musicTheory / loudness / cleanup / automation / timing /
  midiExport / mp3Export / wavExport / trackRole / reverbIR / safetyClip / biquadResponse /
  timeStretch / demoAudio / audioGuard / tempo、autoMix / mastering / presets / referencePitch、
  handoffFormat（zip読み書き・WAVデコード・受け渡し変換込み）。元は未変更。
  audioEngine.ts（HanautAI固有1731行）は持ってこず、`src/app/engine.ts` に再生/書き出し共用グラフを新規実装。
- `src/app/` — model（レーン/テイク/Undoスナップショット/スプライス）、engine（FXチェーン・
  オートメーション・空間バス・マスター・LUFS正規化）、recorder（getUserMedia+AudioWorklet、
  無い環境のみScriptProcessorへフォールバック）、harmonyGen、video（Canvas+MediaRecorder）、
  files（Tauri dialog/fs or ブラウザDL）、themes（Android Themes.java 7色を移植）。
- `src/mcp/` — tools（Android同名14件）、rpc（JSON-RPC 2.0）、relay（リレー接続）。
- `src/storage/projects.ts` — IndexedDB（音声込み）＋自動保存。最近のプロジェクト一覧。
- `src/components/` — LCD波形、レーン、ピッチ編集（全画面）、パネル群（調整/書き出し/プロジェクト/設定）。

## 依存

react / react-dom / @tauri-apps/api / plugin-dialog / plugin-fs に加えて2つだけ追加:
- `@tauri-apps/plugin-websocket`: リレーのスマホ役接続は `Authorization: Bearer` ヘッダー必須だが
  ブラウザWebSocketはヘッダーを付けられない。Tauri側でこのプラグインの登録が必須。
  未登録・ブラウザ実行時は設定画面に理由を表示して接続しない（黙って失敗しない）。
- `@breezystack/lamejs`: MP3書き出し用（HanautAIのmp3Exportが前提。動的importで遅延読込）。
zipはhandoffFormat内蔵の自前実装（外部ライブラリなし）。

## Tauri側への要求（別担当向け）

1. `tauri-plugin-dialog` / `tauri-plugin-fs` / `tauri-plugin-websocket` を登録し、
   capabilitiesで dialog:allow-save、fs:allow-write-file（保存ダイアログで選んだパス）、
   websocket:allow-connect / allow-send / allow-disconnect を許可すること。
2. マイク許可: WebView2側の権限プロンプトを許可すること（getUserMedia）。
3. devUrlは `http://localhost:5173`、frontendDistは `../dist` 前提。

## MCP仕様（デスクトップ差分）

- 転送プロトコルは relay/README.md どおり。接続ID128bit hex・トークン192bit hexを初回生成し
  localStorage保存。再生成はIDとトークンの両方を替える（リレーの仕様上、片方だけは不可）。
- ツールはAndroid版14件と同名・同等。録音開始・削除ツールなし。
- 書き出し系（export_audio / export_stems / export_midi_notes / export_handoff / render_video）は
  保存先フォルダが無いため **base64返却**（fileName / mime / sizeBytes / base64）。
  10MB超はbase64を省略し、その旨をnoteで返す（アプリの書き出しパネルで保存する想定）。
  リレー自体の本文上限は16MiB。
- render_videoは実時間レンダリングのためMCP経由は3分まで。形式は環境依存
  （mp4が使える環境ではmp4、通常はwebm）。UI書き出しも同じ。
- 後勝ち切断（close 4001）を受けたら再接続を止め、設定画面に理由を表示する。

## 実装メモ・既知の近似

- ディエッサーはWeb Audioにサイドチェーンが無いため、歯擦音帯域のピーキングカットで近似。
- ピッチ補正・タイミングワープ・クリーンアップはクリップ単位で焼き込みキャッシュ（設定ハッシュで無効化）。
- 録音はモノラル48kHz。パンチインは選択範囲へクロスフェード付きスプライス。
  ループ録音は周回ごとにテイク分割。コンピングはテイク採用＋選択範囲差し替え。
- デモレーンはモデルプレート5回クリック（歓喜の歌、ハモリステムは生成体験のため除外し4本）。
- 撮影・確認用にURLハッシュ `#demo` `#demo&pitch` `#demo&panel=export|settings|project|track`
  `#demo&theme=黒×紫` が使える（通常利用に影響なし）。

## 未検証

- Tauri実機（WebView2）でのマイク・プラグイン・リレー実接続。
- 実マイクでの録音レイテンシ（伴奏とのずれ補正は未実装）。
- 長尺（5分超）プロジェクトでの解析・PSOLA処理時間とIndexedDB容量。
