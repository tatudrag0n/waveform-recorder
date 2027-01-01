# whisper.cpp 同梱メモ

- 由来: https://github.com/ggml-org/whisper.cpp
  commit `c331e9ca30b539cb5104150cabd654b6d6cd011c`（2026-12-11）
- ライセンス: MIT（このフォルダの `LICENSE`）
- 同梱範囲: `CMakeLists.txt` / `cmake/` / `include/` / `src/` /
  `ggml/`（CPUバックエンドのみ。他バックエンド
  cuda・metal・vulkan 等のフォルダは除外）
- 用途: 歌声からの文字起こし（端末内推論、外部送信なし）。
  JNIブリッジは `../whisper_jni.cpp`、Java側は `WhisperNative.java`。
- モデルは同梱しない。本人が押したときだけ
  `ggml-base-q5_1.bin`（OpenAI Whisper base 多言語 q5_1、MIT、
  59,707,625 bytes）を Hugging Face の
  `ggerganov/whisper.cpp` から任意ダウンロードし、
  SHA-256 を照合してアプリ専用領域へ保存する。
- 更新手順: 上流を clone し、上記範囲を差し替え、除外バックエンドを
  消してから Android ビルドと文字起こし疎通を確認する。
