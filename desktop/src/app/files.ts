/**
 * File save/open: Tauri dialog+fs plugins when running in Tauri,
 * browser download / <input type=file> otherwise. Plugins are imported
 * dynamically so the plain-browser build never touches Tauri internals
 * until a save is actually attempted.
 */
export const isTauri = () =>
  typeof window !== "undefined" && "__TAURI_INTERNALS__" in window;

export async function saveBytes(bytes: Uint8Array, fileName: string, mime = "application/octet-stream"): Promise<string> {
  if (isTauri()) {
    try {
      const { save } = await import("@tauri-apps/plugin-dialog");
      const { writeFile } = await import("@tauri-apps/plugin-fs");
      const path = await save({ defaultPath: fileName });
      if (!path) return "キャンセル";
      await writeFile(path, bytes);
      return path;
    } catch (e) {
      // Fall through to browser download if plugins are not registered.
      console.warn("Tauri save failed, falling back to download", e);
    }
  }
  const blob = new Blob([bytes as BlobPart], { type: mime });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url; a.download = fileName; a.click();
  setTimeout(() => URL.revokeObjectURL(url), 4000);
  return fileName;
}

/**
 * 外部URLを既定ブラウザで開く。Tauriではopenerプラグイン
 * （capabilityで https/http のみ許可）、ブラウザでは新規タブ。
 */
export async function openExternalUrl(url: string): Promise<void> {
  if (isTauri()) {
    const { invoke } = await import("@tauri-apps/api/core");
    await invoke("plugin:opener|open_url", { url, with: null });
    return;
  }
  window.open(url, "_blank", "noopener,noreferrer");
}

export function pickFile(accept: string): Promise<File | null> {
  return new Promise((resolve) => {
    const input = document.createElement("input");
    input.type = "file"; input.accept = accept;
    input.onchange = () => resolve(input.files?.[0] ?? null);
    input.oncancel = () => resolve(null);
    input.click();
  });
}

export const bytesToBase64 = (bytes: Uint8Array): string => {
  let s = "";
  const CHUNK = 0x8000;
  for (let i = 0; i < bytes.length; i += CHUNK) {
    s += String.fromCharCode(...bytes.subarray(i, i + CHUNK));
  }
  return btoa(s);
};
export const base64ToBytes = (b64: string): Uint8Array => {
  const bin = atob(b64.replace(/\s/g, ""));
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
};
