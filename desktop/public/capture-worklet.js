// AudioWorklet processor for microphone capture.
// Served as a static same-origin file so it loads under a strict CSP
// (script-src 'self'); a Blob URL module is blocked by that policy in
// WebView2/Chromium, which broke recording in v0.1.0.
class Capture extends AudioWorkletProcessor {
  process(inputs) {
    const ch = inputs[0] && inputs[0][0];
    if (ch) this.port.postMessage(ch.slice(0));
    return true;
  }
}
registerProcessor("utaite-capture", Capture);
