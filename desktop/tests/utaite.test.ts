import { describe, expect, it } from "vitest";
import { clipFromChannels, newLane, newProject, type AppProject } from "../src/app/model";
import {
  buildPostText, cueAt, defaultUtaite, estimateLyricCues, FINISH_CEILING_DBTP,
  FINISH_CORRECTION, FINISH_TARGET_LUFS, mouthStateForLevel, normalizeUtaite,
  parseLyrics, runFinish, safeFileBase, VIDEO_STYLES, voicedSpans,
} from "../src/app/utaite";

const SR = 48000;
function sine(freq: number, sec: number, amp = 0.4): Float32Array {
  const out = new Float32Array(Math.floor(SR * sec));
  for (let i = 0; i < out.length; i++) {
    const t = i / SR;
    out[i] = amp * (Math.sin(2 * Math.PI * freq * t) + 0.3 * Math.sin(4 * Math.PI * freq * t)) / 1.3;
  }
  return out;
}

function songProject(): AppProject {
  const project = newProject("テスト曲");
  const vocal = project.tracks[0];
  vocal.pitch = { ...vocal.pitch, keyRoot: 0, scale: "major" };
  vocal.clips = [clipFromChannels("ボーカル", [sine(261.63, 1.2)], SR, 0)]; // C4
  vocal.takes = [{
    id: "take-1", name: "テイク1", channels: [sine(261.63, 1.2)],
    sampleRate: SR, createdAt: 1,
  }];
  const inst = newLane("伴奏", "instrument");
  inst.clips = [clipFromChannels("伴奏", [sine(130.81, 1.2), sine(130.81, 1.2)], SR, 0)];
  project.tracks = [vocal, inst];
  return project;
}

describe("仕上げパイプライン (runFinish)", () => {
  it("弱めピッチ補正＋上下ハモリ＋おまかせミックス＋マスター -8.5/TP-1", () => {
    const result = runFinish(songProject(), { harmonyUpper: true, harmonyLower: true });
    const p = result.project;
    const vocal = p.tracks.find((t) => t.role === "vocal")!;
    expect(vocal.pitch.enabled).toBe(true);
    expect(vocal.pitch.correction).toBe(FINISH_CORRECTION);
    expect(FINISH_CORRECTION).toBeLessThan(0.85); // 弱め既定
    const harmony = p.tracks.filter((t) => t.role === "harmony");
    expect(harmony).toHaveLength(2);
    expect(p.tracks.length).toBeLessThanOrEqual(4);
    expect(p.master.targetLufs).toBe(FINISH_TARGET_LUFS);
    expect(p.master.limiterEnabled).toBe(true);
    expect(p.master.limiterCeilingDb).toBe(FINISH_CEILING_DBTP);
    expect(result.steps.length).toBe(4);
    // テイクは仕上げ後も保持される
    expect(vocal.takes).toHaveLength(1);
    expect(vocal.takes[0].id).toBe("take-1");
  });

  it("ハモリOFFでは追加されず、再実行してもハモリが増殖しない", () => {
    const once = runFinish(songProject(), { harmonyUpper: true, harmonyLower: false });
    expect(once.project.tracks.filter((t) => t.role === "harmony")).toHaveLength(1);
    const twice = runFinish(once.project, { harmonyUpper: true, harmonyLower: false });
    expect(twice.project.tracks.filter((t) => t.role === "harmony")).toHaveLength(1);
    const off = runFinish(twice.project, { harmonyUpper: false, harmonyLower: false });
    expect(off.project.tracks.filter((t) => t.role === "harmony")).toHaveLength(0);
  });

  it("歌唱が無ければ理由付きで失敗する", () => {
    expect(() => runFinish(newProject(), { harmonyUpper: true, harmonyLower: false }))
      .toThrow(/録音/);
  });

  it("元のプロジェクトを変更しない（Undo前提）", () => {
    const before = songProject();
    const trackCount = before.tracks.length;
    runFinish(before, { harmonyUpper: true, harmonyLower: true });
    expect(before.tracks).toHaveLength(trackCount);
    expect(before.master.targetLufs).not.toBe(FINISH_TARGET_LUFS + 100);
  });
});

describe("歌詞字幕タイミング", () => {
  it("parseLyrics は空行を落とす", () => {
    expect(parseLyrics("一行目\n\n 二行目 \r\n三行目")).toEqual(["一行目", "二行目", "三行目"]);
    expect(parseLyrics("")).toEqual([]);
  });

  it("voicedSpans は近いブロブをつなぎ、遠い無音で分ける", () => {
    const spans = voicedSpans([
      { startTime: 0.0, endTime: 0.5 },
      { startTime: 0.7, endTime: 1.0 },
      { startTime: 3.0, endTime: 3.8 },
    ], 0.2);
    expect(spans).toHaveLength(2);
    expect(spans[0].start).toBeCloseTo(0.2);
    expect(spans[0].end).toBeCloseTo(1.2);
    expect(spans[1].start).toBeCloseTo(3.2);
  });

  it("歌唱区間に割り当てられ、無音区間を飛ばす", () => {
    const lines = ["あいうえお", "かきくけこ", "さしすせそ", "たちつてと"];
    const spans = [{ start: 1, end: 3 }, { start: 6, end: 8 }];
    const cues = estimateLyricCues(lines, spans, 10);
    expect(cues).toHaveLength(4);
    expect(cues[0].start).toBeCloseTo(1, 1);
    // 後半の行は2つ目のフレーズ（6秒以降）に来る
    expect(cues[3].start).toBeGreaterThan(6);
    expect(cues[3].end).toBeLessThanOrEqual(8.01);
    for (let i = 1; i < cues.length; i++) {
      expect(cues[i].start).toBeGreaterThanOrEqual(cues[i - 1].start);
    }
  });

  it("ブロブが無ければ均等割り、offsetで全体がずれる", () => {
    const cues = estimateLyricCues(["あ", "い", "う", "え"], [], 8);
    expect(cues[0].start).toBeCloseTo(0);
    expect(cues[2].start).toBeCloseTo(4, 0);
    const shifted = estimateLyricCues(["あ", "い"], [], 8, 0.5);
    expect(shifted[0].start).toBeCloseTo(0.5);
    expect(estimateLyricCues([], [], 8)).toEqual([]);
    expect(estimateLyricCues(["あ"], [], 0)).toEqual([]);
  });

  it("cueAt は現在行とカラオケ進捗を返す", () => {
    const cues = [
      { text: "あ", start: 0, end: 2 },
      { text: "い", start: 2, end: 4 },
    ];
    expect(cueAt(cues, 1)).toEqual({ index: 0, progress: 0.5 });
    expect(cueAt(cues, 3).index).toBe(1);
    expect(cueAt(cues, 99).index).toBe(1);
  });
});

describe("投稿文・ファイル名", () => {
  it("曲名とハッシュタグ雛形を含む", () => {
    const text = buildPostText("夜に駆ける");
    expect(text).toContain("「夜に駆ける」歌ってみた");
    expect(text).toContain("#歌ってみた");
    expect(text).toContain("#utAIte");
  });
  it("曲名空欄でも壊れない", () => {
    expect(buildPostText("")).toContain("「無題」歌ってみた");
    expect(safeFileBase("a/b:c d")).toBe("a_b_c_d");
    expect(safeFileBase("")).toBe("utaite");
  });
});

describe("立ち絵・スタイル設定", () => {
  it("既定は立ち絵なし・口パク/揺れON、旧保存を補完する", () => {
    const d = defaultUtaite();
    expect(d.character.imageDataUrl).toBeNull();
    expect(d.character.lipSync).toBe(true);
    expect(d.character.sway).toBe(true);
    const merged = normalizeUtaite({ title: "曲", character: { scale: 0.5 } as never });
    expect(merged.title).toBe("曲");
    expect(merged.character.scale).toBe(0.5);
    expect(merged.character.mask).toBe("none");
    expect(normalizeUtaite(undefined, "既定名").title).toBe("既定名");
  });
  it("スタイルは8種そろっている", () => {
    expect(VIDEO_STYLES.map((s) => s.id)).toEqual(
      ["character", "waveform", "tracks", "karaoke", "lyrics", "jacket",
        "full-lyrics", "text-pv"]);
  });
  it("立ち絵のオフセットとスケールは保存・復元で範囲内に収まる", () => {
    const s = normalizeUtaite({
      videoStyle: "text-pv",
      character: { scale: 1.5, offsetX: 0.2, offsetY: -0.1 } as never,
    });
    expect(s.videoStyle).toBe("text-pv");
    expect(s.character.scale).toBe(1.5);
    expect(s.character.offsetX).toBe(0.2);
    expect(s.character.offsetY).toBe(-0.1);
    expect(s.character.originalImageDataUrl).toBeNull();
    const clamped = normalizeUtaite({
      videoStyle: "unknown" as never,
      character: { scale: 99, offsetX: 5, offsetY: Number.NaN } as never,
    });
    expect(clamped.videoStyle).toBe("character");
    expect(clamped.character.scale).toBeLessThanOrEqual(1.8);
    expect(clamped.character.offsetX).toBeLessThanOrEqual(0.75);
    expect(clamped.character.offsetY).toBe(0);
    // 旧保存（オフセット無し）は0で補完される
    expect(normalizeUtaite({ character: { scale: 0.5 } as never }).character.offsetX).toBe(0);
  });
  it("口パク判定は音量しきい値で切り替わる", () => {
    expect(mouthStateForLevel(0)).toBe("closed");
    expect(mouthStateForLevel(0.3)).toBe("half");
    expect(mouthStateForLevel(0.9)).toBe("open");
  });
});

describe("簡易/詳細モードと画面圧縮", () => {
  it("既定は簡易モード・歌う画面・補正は弱め既定", () => {
    const d = defaultUtaite();
    expect(d.mode).toBe("simple");
    expect(d.step).toBe("sing");
    expect(d.pitchCorrection).toBe(FINISH_CORRECTION);
  });

  it("旧数値ステップを新画面へ移行する（1,2→歌う / 3→仕上げ / 4→動画 / 5→投稿）", () => {
    const legacy = (step: number) =>
      normalizeUtaite({ step } as never).step;
    expect(legacy(1)).toBe("sing");
    expect(legacy(2)).toBe("sing");
    expect(legacy(3)).toBe("finish");
    expect(legacy(4)).toBe("video");
    expect(legacy(5)).toBe("post");
    expect(normalizeUtaite({ step: 3, mode: "detail" } as never).step).toBe("finish");
  });

  it("モードと設定は保存値をそのまま引き継ぐ（切替で作業が消えない）", () => {
    const s = normalizeUtaite({
      mode: "detail", step: "video", title: "曲", lyrics: "歌詞",
      pitchCorrection: 0.85, harmonyLower: true, aspect: "16:9",
    });
    expect(s.mode).toBe("detail");
    expect(s.title).toBe("曲");
    expect(s.lyrics).toBe("歌詞");
    expect(s.pitchCorrection).toBe(0.85);
    expect(s.harmonyLower).toBe(true);
    expect(s.aspect).toBe("16:9");
    // 簡易へ戻しても設定値は残る
    const back = normalizeUtaite({ ...s, mode: "simple" });
    expect(back.pitchCorrection).toBe(0.85);
    expect(back.aspect).toBe("16:9");
  });

  it("詳細モードの補正の強さが仕上げに反映される", () => {
    const strong = runFinish(songProject(), { harmonyUpper: false, harmonyLower: false, correction: 0.85 });
    expect(strong.project.tracks.find((t) => t.role === "vocal")!.pitch.correction).toBe(0.85);
    const none = runFinish(songProject(), { harmonyUpper: false, harmonyLower: false, correction: 0 });
    expect(none.project.tracks.find((t) => t.role === "vocal")!.pitch.correction).toBe(0);
    // 画面文言に専門用語を出さない
    expect(strong.summary).not.toContain("LUFS");
    expect(strong.steps.join()).not.toContain("LUFS");
  });
});
