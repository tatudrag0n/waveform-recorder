# 波形レコーダー (Waveform Recorder)

Waveform Recorder is a native Android app that records audio, lets you trim it, and exports it as an animated waveform MP4 video (9:16 for Instagram Reels / Shorts, 1:1, or 16:9) that you can share straight from the app. It is written in pure Java with zero external dependencies — the APK is about 41 KB — and has no ads, no account, and no internet permission: recording and video export happen entirely on your device.

録音して、波形動画にして、Instagramリール等へ出すためのネイティブAndroidアプリ。
純Java単一Activity構成、外部依存なし。

> スクリーンショットは未掲載です（実機での確認後に追加予定）。

## 既存ツールとの違い

波形動画を作るツール自体は珍しくありませんが、多くは「音声ファイルをアップロードして変換するWebサービス」か「動画編集アプリの一機能」です。
このアプリは**録音からトリミング、波形動画の書き出し、共有までを1つのアプリで完結**させることに絞っています。

- 録音したその場で波形動画にできる（ファイルを別アプリへ移す必要がない）
- 既存の音声ファイルの取り込みにも対応するので、録り直しなしでも使える
- 広告・アカウント・インターネット権限なし。音声が端末の外に出ない
- 外部ライブラリ依存ゼロ、APK約41KB

## 機能

- 録音: 48kHzモノラルPCM16（対応端末ではUNPROCESSED、なければMIC）。
  ライブ波形・経過時間・レベル表示、一時停止/再開、WAVをアプリ内に保存。
- 再生プレビュー: 波形上の再生ヘッドが同期。波形タップ/ドラッグでシーク。
- トリミング: 開始/終了スライダー。再生と書き出しの両方に反映。
- タイトル入力: 曲名等を動画に描画。
- 波形動画書き出し: MediaCodec(H.264, COLOR_FormatSurface + GLES2テクスチャ描画)
  + AAC + MediaMuxer。9:16 (1080x1920) / 1:1 (1080x1080) / 16:9 (1920x1080)、30fps。
  再生済み部分が紫に色付く波形アニメーション、タイトル、経過/全体時間、進捗バー。
  進捗表示とキャンセル付き。完成MP4は Movies/WaveformRecorder に保存し共有可能。
- WAV保存/共有: Music/WaveformRecorder へ保存、共有Intent対応。
- 音声取り込み: 既存のWAV/MP3等を読み込んで同じく波形動画化できる
  （モノラル48kHzへ変換、30分まで）。

## 使い方

1. ●ボタンで録音開始（初回はマイク権限を許可）→歌う→■で停止。
   または「音声を取り込む」で既存ファイルを選択。
2. ▶再生で確認し、開始/終了スライダーでトリミング。
3. タイトル（曲名）を入力し、動画サイズを選ぶ（リールなら9:16のまま）。
4. 「波形動画を書き出す」→完了すると Movies/WaveformRecorder に保存される。
5. 「動画を共有」からInstagram等へ。WAVだけ欲しい場合は「WAV保存」「WAV共有」。

## ビルド

### 一般のビルド（Android Studio / Gradle）

Android Studioでこのフォルダを開くか、コマンドラインで:

```sh
./gradlew assembleDebug
```

- 必要なもの: JDK 17、Android SDK（compileSdk 35、minSdk 26）。
- 署名設定が無い状態でもビルドできます。その場合、debugビルドは標準の
  デバッグ鍵で署名され、releaseビルドは未署名で生成されます。
- 自分の鍵で署名したい場合は `signing/keystore.properties` を作成してください
  （`storeFile` / `storePassword` / `keyAlias` / `keyPassword` の4項目。
  このファイルと鍵ファイルは `.gitignore` 済みです。コミットしないでください）。

### メンテナ用ビルド

```sh
./build.sh
```

- 署名鍵が無いと失敗し、ビルド後に apksigner で signer SHA-256 を
  `signing/expected-signer-sha256.txt` と照合します（不一致なら失敗）。
  これは配布APKの署名が変わって上書きインストールできなくなる事故を防ぐためです。
- 環境固有のパスは環境変数で上書きできます
  （`WAVEREC_ENV_FILE`、`GRADLE_TOOLCHAIN_DIR`、`GRADLE_INIT_SCRIPT`、`DELIVERABLE_DIR`）。

## テスト

```sh
./tests/run.sh
```

波形ピーク計算・トリミング範囲・時間計算などの純Javaロジック（WaveMath）を
デスクトップJVMで検証する。録音・書き出しの実機確認は端末が必要。

## ライセンス

[MIT License](LICENSE)
