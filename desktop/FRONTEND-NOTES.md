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
  files（Tauri dialog/fs or ブラウザDL）、themes（ベース4種×アクセント8種の2軸、Androidと共通パレット）。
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
  `#demo&theme=silver-red`（旧名 `#demo&theme=黒×紫` も可）が使える（通常利用に影響なし）。

## 未検証

- Tauri実機（WebView2）でのマイク・プラグイン・リレー実接続。
- 実マイクでの録音レイテンシ（伴奏とのずれ補正は未実装）。
- 長尺（5分超）プロジェクトでの解析・PSOLA処理時間とIndexedDB容量。

## 歌ってみたフロー（v0.2.0）

トップバーの「歌ってみたを作る」から全画面フローに入る。ステップは
歌う（伴奏→歌詞→録音）→仕上げ→見た目→投稿の4つで、簡易/詳細切替は
v0.4.0で廃止した（細かい調整は各ステップ内の展開）。状態は
`AppProject.utaite` に保存され
自動保存（IndexedDB）で途中再開できる。立ち絵・背景画像は縮小した
data URL でプロジェクト内に保持する（CSP `img-src data:` の範囲内）。

1. 歌う: 伴奏（ファイル/D&D/YouTubeカラオケ/デモ）、曲名と歌詞
   （LRCLIB検索・貼り付け・文字起こし・手入力）、カウントイン付き録音。
   歌唱レーンは潰さず、無ければ録音用に自動で用意する。
   テイク採用はスタジオの「音の調整」パネルが正規の場所。
3. 仕上げ: 「仕上げ」1ボタンでピッチ補正（弱め50%）→ハモリ生成（上下任意）
   →おまかせミックス→マスター（-8.5 LUFS / TP -1.0）。1回の更新として
   Undo可能。再実行時は既存ハモリを作り直す（増殖しない）。個別調整は
   スタジオ画面で従来どおり。
4. 動画: スタイル6種（立ち絵＋字幕 / 波形＋字幕 / トラック映像 /
   カラオケ字幕 / シンプル歌詞 / ジャケット風）をミニプレビューで見比べて
   選択。縦9:16・正方形1:1・横16:9、背景はベース×アクセント2軸 or 画像、
   歌詞字幕は音符ブロブの歌唱区間から行単位で自動推定し手動ずらし可。
   立ち絵は透過PNG想定（円形/矩形マスク可）、位置・大きさ・影・縁取り、
   口パク差分（半開き/全開）の登録、音量連動リップシンクとビート揺れ
   （音連動のみ、ON/OFF可）。プレビューと書き出しは同じ描画関数を使う。
5. 投稿: スタイル連動サムネイル（立ち絵＋曲名）、投稿文雛形（コピー可）、
   動画＋サムネイル＋投稿文のzipセット保存。直接投稿はしない。

実装は `src/app/utaite.ts`（仕上げ・字幕タイミング・投稿文の純粋ロジック）、
`src/app/video.ts`（6スタイル描画・サムネイル・実時間書き出し）、
`src/components/UtaitePanel.tsx`（フロー画面）。MCP `render_video` も
6スタイルを受け付ける（ツール数は14件のまま）。
撮影用ハッシュ: `#demo&utaite=1..5`、`&style=karaoke` 等、`&aspect=1:1` 等。

v0.2.1 で歌詞表示を定番フォーマット分析（`../UTAITE-VIDEO-ANALYSIS.md`）に
合わせて作り直した。字幕寸法・安全領域は `src/app/subtitleLayout.ts` に分離し
単体テストで固定。縦9:16は字幕ボックス下端70%・中心45%・最大幅74%で
Shorts/Reels UI帯を避け、現在行は最大2行折り返しで収まる最大サイズ、
次行は65%サイズで薄く下に出す。横16:9は下部字幕（下端88%）。
動画ステップは設定をタブ化し、プレビューが表示領域を最大限使う
（書き出しと同解像度で描画）。確認スクショは `screenshots/v021-*.png`。
