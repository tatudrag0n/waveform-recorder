# 受け渡しプロジェクト形式 v1（utAIte WR-25 ⇔ HanautAI）

## 役割分担

- **utAIte WR-25**（Android）: 歌唱の録音・編集・MIX・書き出し。
- **HanautAI**（Web）: 鼻歌からの作曲。
- 両者は統合しない。別プロダクトとして開発し、この形式でプロジェクトを受け渡す。

主用途は2方向。

1. HanautAIで作った伴奏・ガイドメロディをutAIteへ渡して、歌を録る。
2. utAIteで録った歌をHanautAIへ渡して、作曲側で使う。

## コンテナ

音声込みzip。拡張子は `.zip`（中身で判定する）。

```
project.json
tracks/<track-id>.wav
```

- WAVはPCM16。モノラルまたはステレオ。サンプルレートはファイルごとに保持し、`project.json` の `sampleRate` はプロジェクト基準値。
- zip内のパスは相対パスのみ。`..` を含むエントリは読み込み側で拒否する。

## project.json

```json
{
  "format": "utaite-handoff",
  "version": 1,
  "title": "曲名",
  "sourceApp": "utaite-wr25",
  "exportedAt": "2026-12-30T22:30:00+09:00",
  "sampleRate": 48000,
  "bpm": 120,
  "master": {
    "targetLufs": -8.5,
    "limiter": true,
    "glue": 0.0,
    "fadeInSec": 0.0,
    "fadeOutSec": 0.0,
    "normalize": true
  },
  "exportStyle": { "videoStyle": "waveform", "aspect": "9:16" },
  "tracks": [
    {
      "id": "t1",
      "name": "ボーカル",
      "role": "vocal",
      "file": "tracks/t1.wav",
      "offsetMs": 0,
      "gainDb": 0.0,
      "pan": 0.0,
      "mute": false,
      "solo": false,
      "trimStartMs": 0,
      "trimEndMs": null,
      "fx": {
        "eqLowDb": 0.0, "eqMidDb": 0.0, "eqHighDb": 0.0,
        "comp": 0.0, "deess": 0.0, "saturation": 0.0,
        "doubler": 0.0, "reverb": 0.0, "delay": 0.0
      },
      "pitchEdit": {
        "applied": false,
        "keyRoot": 0,
        "scale": "major",
        "correction": 0.0,
        "blobs": [
          { "startSec": 0.0, "endSec": 0.5, "rawMidi": 60.2, "targetMidi": 60.0 }
        ]
      }
    }
  ]
}
```

### フィールド規則

- `format` は必須。`"utaite-handoff"` 以外は読み込み拒否。
- `version` は必須整数。読み込み側が知らない大きいバージョンでも、知っているフィールドだけ読んで開く（前方互換）。ただし `format` 不一致は拒否。
- 未知フィールドは無視する。欠けたフィールドは既定値で補う。
- `sourceApp`: `"utaite-wr25"` または `"hanautai"`。
- `role`: `vocal` / `harmony` / `instrument` / `bass` / `drums`。未知の値は `vocal` として扱う。ガイドメロディは `instrument` で渡し、名前で区別する（例: 「ガイドメロディ」）。
- `pan`: -1.0（左）〜 1.0（右）。`gainDb`: dB。
- `trimEndMs`: `null` は末尾まで。
- `fx` の各値は 0.0〜1.0 の量（EQだけdB）。表現できない側は無視してよい。無視した値は再書き出しで失われてよい（受け渡し形式であり、内部保存形式ではない）。
- `pitchEdit.applied`: 補正済み音声がWAVに焼かれているか。`blobs` は音符単位の編集内容で、表現できる側だけが読む。
- `master.targetLufs`: `null` はラウドネス正規化なし。
- `exportStyle`: utAIte側の書き出し設定。HanautAI側は無視してよい。

### 渡るもの・渡らないもの

渡る: トラック音声、名前、役割、配置（offset/trim）、音量・パン・ミュート/ソロ、FX量、ピッチ編集の概要、マスター設定、BPM、タイトル。

渡らない: 各アプリ内部の詳細状態（HanautAIの作曲データ・MIDI・オートメーション詳細、utAIteのテーマ・カウントイン等の機材設定）。それらは各アプリの内部保存形式が正。

## v1拡張フィールド（v2.10.0で追記）

未知フィールド無視の規則により、古い読み込み側は以下を無視して開ける。
新しい読み込み側は、あれば読む。

- `master.eqLowDb` / `eqMidDb` / `eqHighDb`: マスターEQ（dB、AIマスタリングの結果）。
- `tracks[].pitchEdit.blobs[].timingShiftSec`: 音符タイミングのずれ（秒、-0.5〜0.5）。
- `tracks[].pitchEdit.blobs[].timingStretch`: 音符の伸縮（0.5〜2、1が無変更）。
- `tracks[].pitchEdit.blobs[].muted`: 音符の無音化。
- `tracks[].automation`: オートメーション点列。
  `{"volumeDb": [{"timeSec": 0.0, "value": 0.0}], "pan": [...],
  "sendReverb": [...], "sendDelay": [...]}`。
  値の範囲は volumeDb -60〜6、pan -1〜1、センド 0〜1。点の間は線形補間し、
  範囲外は端の値を保持する。空・欠落は静的な音量・パン・FX量を使う。
- `tracks[].takes`: `{"count": テイク数, "compRegions":
  [{"startSec": 0.0, "endSec": 1.0, "takeIndex": 0}]}`。
  テイク音声そのものは渡さない。コンプ済みの音声がトラックWAVとして渡り、
  区間情報は「どこをどのテイクで差し替えたか」の記録として渡る。

読み込み側の扱い（utAIte実装）:

- ステレオWAVはモノラルへ落とし、サンプルレートが違えばプロジェクト基準へ変換する。
- `trimStartMs` / `trimEndMs` があれば切り取り、`offsetMs` へ繰り込む。
- トラック数が読み込み側の上限（utAIteは4本）を超えた分は読み込まず、その旨を表示する。
