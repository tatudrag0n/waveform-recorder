import type { AutomationParam, AutomationPoint, Track } from "../types/studio";

/** Automation lane evaluation shared by live playback and offline render. */

export const AUTOMATION_RANGES: Record<AutomationParam, { min: number; max: number }> = {
  volumeDb: { min: -60, max: 6 },
  pan: { min: -1, max: 1 },
  sendReverb: { min: 0, max: 1 },
  sendDelay: { min: 0, max: 1 },
};

export function sortPoints(points: AutomationPoint[]): AutomationPoint[] {
  return [...points]
    .filter((p) => Number.isFinite(p.time) && Number.isFinite(p.value))
    .sort((a, b) => a.time - b.time);
}

/** Linear interpolation; holds first/last value outside the lane. */
export function automationValueAt(
  points: AutomationPoint[] | undefined,
  timeSec: number,
  fallback: number,
): number {
  if (!points || points.length === 0) return fallback;
  const sorted = sortPoints(points);
  if (timeSec <= sorted[0].time) return sorted[0].value;
  const last = sorted[sorted.length - 1];
  if (timeSec >= last.time) return last.value;
  for (let i = 0; i < sorted.length - 1; i++) {
    const a = sorted[i];
    const b = sorted[i + 1];
    if (timeSec >= a.time && timeSec <= b.time) {
      const span = Math.max(1e-9, b.time - a.time);
      return a.value + ((b.value - a.value) * (timeSec - a.time)) / span;
    }
  }
  return fallback;
}

export function trackAutomationValue(
  track: Track,
  param: AutomationParam,
  timeSec: number,
): number {
  const fallback =
    param === "volumeDb" ? track.volumeDb
    : param === "pan" ? track.pan
    : param === "sendReverb" ? track.sendReverb
    : track.sendDelay;
  return automationValueAt(track.automation?.[param], timeSec, fallback);
}

export function hasAutomation(track: Track): boolean {
  return Object.values(track.automation ?? {}).some((pts) => (pts?.length ?? 0) > 0);
}

/** Insert or replace a point (within 30ms) and return the new lane. */
export function upsertAutomationPoint(
  points: AutomationPoint[] | undefined,
  point: AutomationPoint,
  param: AutomationParam,
): AutomationPoint[] {
  const range = AUTOMATION_RANGES[param];
  const clamped = {
    time: Math.max(0, point.time),
    value: Math.max(range.min, Math.min(range.max, point.value)),
  };
  const rest = (points ?? []).filter((p) => Math.abs(p.time - clamped.time) > 0.03);
  return sortPoints([...rest, clamped]);
}
