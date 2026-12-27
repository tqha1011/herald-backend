import { useState, type CSSProperties, type ReactNode } from 'react';

interface Props {
  label: ReactNode;
  value: number;
  min?: number;
  max: number;
  step: number;
  unit: string;
  onCommit: (value: number) => void;
}

/** Sends on release, not on every pixel of the drag. */
export function Slider({ label, value, min = 0, max, step, unit, onCommit }: Props) {
  const [draft, setDraft] = useState<number | null>(null);
  const shown = draft ?? value;
  const commit = () => {
    if (draft === null) return;
    onCommit(draft);
    setDraft(null);
  };
  return (
    <label className="slider">
      <span>{label}</span>
      <input type="range" min={min} max={max} step={step} value={shown}
        style={{ '--fill': `${((shown - min) / (max - min)) * 100}%` } as CSSProperties}
        onChange={(e) => setDraft(Number(e.target.value))} onPointerUp={commit} onKeyUp={commit} onBlur={commit} />
      <output>{shown}{unit}</output>
    </label>
  );
}
