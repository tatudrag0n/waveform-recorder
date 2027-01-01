import type { ReactNode } from "react";

export function Key(props: {
  children: ReactNode; onClick?: () => void; title?: string;
  variant?: "primary" | "accent-on" | "rec" | "rec-on" | "";
  small?: boolean; disabled?: boolean; pressed?: boolean; className?: string;
}) {
  return (
    <button
      className={`key ${props.variant ?? ""} ${props.small ? "small" : ""} ${props.pressed ? "pressed" : ""} ${props.className ?? ""}`}
      onClick={props.onClick} title={props.title} disabled={props.disabled}
    >{props.children}</button>
  );
}

export function Slider(props: {
  label: string; value: number; min: number; max: number; step?: number;
  format?: (v: number) => string; onChange: (v: number) => void;
}) {
  return (
    <div className="ctl-line">
      <span className="silk">{props.label}</span>
      <input type="range" min={props.min} max={props.max} step={props.step ?? 0.01}
        aria-label={props.label}
        value={props.value} onChange={(e) => props.onChange(Number(e.target.value))} />
      <span className="val">{props.format ? props.format(props.value) : props.value.toFixed(2)}</span>
    </div>
  );
}

/** 行全体が押せるトグル（ラベル側を押しても切り替わる）。 */
export function Toggle(props: { label: string; on: boolean; onChange: (on: boolean) => void }) {
  return (
    <button type="button" className="toggle-line" aria-pressed={props.on}
      onClick={() => props.onChange(!props.on)}>
      <span>{props.label}</span>
      <span className={`switch ${props.on ? "on" : ""}`} aria-hidden="true" />
    </button>
  );
}

export function Group(props: { title: string; children: ReactNode; collapsed?: boolean }) {
  if (props.collapsed) {
    return (
      <details className="group group-collapsed">
        <summary className="silk">{props.title}</summary>
        {props.children}
      </details>
    );
  }
  return <div className="group"><span className="silk">{props.title}</span>{props.children}</div>;
}
