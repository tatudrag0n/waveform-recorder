/**
 * MP3 export via @breezystack/lamejs (pure JS, MIT), dynamically imported so the
 * encoder only loads when exporting. Works in every browser, no server.
 */

interface Mp3EncoderLike {
  encodeBuffer(left: Int16Array, right?: Int16Array): Int8Array;
  flush(): Int8Array;
}

function floatToInt16(input: Float32Array): Int16Array {
  const out = new Int16Array(input.length);
  for (let i = 0; i < input.length; i++) {
    const v = Math.max(-1, Math.min(1, input[i]));
    out[i] = v < 0 ? Math.round(v * 0x8000) : Math.round(v * 0x7fff);
  }
  return out;
}

export async function encodeMp3(
  channels: Float32Array[],
  sampleRate: number,
  bitrateKbps = 192,
): Promise<Uint8Array> {
  const lamejs = (await import("@breezystack/lamejs")) as unknown as {
    Mp3Encoder: new (channels: number, sampleRate: number, bitrate: number) => Mp3EncoderLike;
    default?: { Mp3Encoder: new (channels: number, sampleRate: number, bitrate: number) => Mp3EncoderLike };
  };
  const Mp3Encoder = lamejs.Mp3Encoder ?? lamejs.default?.Mp3Encoder;
  if (!Mp3Encoder) throw new Error("MP3エンコーダを読み込めませんでした");
  const numCh = Math.min(2, Math.max(1, channels.length));
  const encoder = new Mp3Encoder(numCh, sampleRate, bitrateKbps);
  const left = floatToInt16(channels[0]);
  const right = numCh > 1 ? floatToInt16(channels[1]) : undefined;
  const chunks: Uint8Array[] = [];
  const block = 1152;
  for (let i = 0; i < left.length; i += block) {
    const l = left.subarray(i, i + block);
    const r = right?.subarray(i, i + block);
    const encoded = r ? encoder.encodeBuffer(l, r) : encoder.encodeBuffer(l);
    if (encoded.length > 0) chunks.push(new Uint8Array(encoded));
  }
  const tail = encoder.flush();
  if (tail.length > 0) chunks.push(new Uint8Array(tail));
  const total = chunks.reduce((a, c) => a + c.length, 0);
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.length;
  }
  if (out.length === 0) throw new Error("MP3エンコード結果が空でした");
  return out;
}
