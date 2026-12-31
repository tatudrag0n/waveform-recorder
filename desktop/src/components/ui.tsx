import type { ReactNode } from "react";

export function Key(props: {
  children: ReactNode; onClick?: () => void; title?: string;
  variant?: "primary" | "accent-on" | "rec" | "rec-on" | "";
  small?: boolean; disabled?: boolean; pressed?: boolean;
}) {
  return (
    <button
      className={`key ${props.variant ?? ""} ${props.small ? "small" : ""} ${props.pressed ? "pressed" : ""}`}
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
        value={props.value} onChange={(e) => props.onChange(Number(e.target.value))} />
      <span className="val">{props.format ? props.format(props.value) : props.value.toFixed(2)}</span>
    </div>
  );
}

export function Toggle(props: { label: string; on: boolean; onChange: (on: boolean) => void }) {
  return (
    <div className="toggle-line">
      <span>{props.label}</span>
      <button className={`switch ${props.on ? "on" : ""}`} aria-pressed={props.on}
        onClick={() => props.onChange(!props.on)} />
    </div>
  );
}

export function Group(props: { title: string; children: ReactNode }) {
  return <div className="group"><span className="silk">{props.title}</span>{props.children}</div>;
}
