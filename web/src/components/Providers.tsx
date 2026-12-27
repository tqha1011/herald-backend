import { useState } from 'react';
import type { ProviderConfig } from '../lib/api';
import type { ProviderName } from '../lib/board';

interface Props {
  configs: Record<ProviderName, ProviderConfig>;
  onTune: (provider: ProviderName, config: ProviderConfig) => void;
}

export function Providers({ configs, onTune }: Props) {
  return (
    <section className="panel providers" aria-labelledby="providers-title">
      <header>
        <h2 id="providers-title">Provider faults</h2>
        <p className="note">The last settings sent from this tab.</p>
      </header>
      {(['primary', 'secondary'] as const).map((name) => (
        <fieldset key={name}>
          <legend>{name === 'primary' ? 'Primary' : 'Secondary'}</legend>
          <Slider label="Errors" value={Math.round(configs[name].errorRate * 100)} max={100} step={5} unit="%"
            onCommit={(v) => onTune(name, { ...configs[name], errorRate: v / 100 })} />
          <Slider label="Latency" value={configs[name].latencyMs} max={1500} step={50} unit=" ms"
            onCommit={(v) => onTune(name, { ...configs[name], latencyMs: v })} />
        </fieldset>
      ))}
      <p className="note">The gateway is not told about these changes. It finds out by calling: too many failures and it cuts the provider off, then tries again every 30 s.</p>
    </section>
  );
}

interface SliderProps {
  label: string;
  value: number;
  max: number;
  step: number;
  unit: string;
  onCommit: (value: number) => void;
}

/** Sends on release, not on every pixel of the drag. */
function Slider({ label, value, max, step, unit, onCommit }: SliderProps) {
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
      <input type="range" min={0} max={max} step={step} value={shown}
        style={{ '--fill': `${(shown / max) * 100}%` } as React.CSSProperties}
        onChange={(e) => setDraft(Number(e.target.value))} onPointerUp={commit} onKeyUp={commit} onBlur={commit} />
      <output>{shown}{unit}</output>
    </label>
  );
}
