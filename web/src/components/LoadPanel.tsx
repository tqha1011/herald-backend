import type { Lane } from '../lib/board';
import { PRESETS, totalPerSecond, type Load } from '../lib/load';
import { Slider } from './Slider';
import { LANE_NAMES } from './Stage';

const RATES: { lane: Lane; max: number; step: number }[] = [
  { lane: 'OTP', max: 50, step: 1 },
  { lane: 'TXN', max: 200, step: 5 },
  { lane: 'MARKETING', max: 400, step: 10 },
];

interface Props {
  load: Load;
  sending: boolean;
  onChange: (load: Load) => void;
}

export function LoadPanel({ load, sending, onChange }: Props) {
  const perSecond = totalPerSecond(load);
  return (
    <section className="panel load" aria-labelledby="load-title">
      <header>
        <h2 id="load-title">Rush hour load</h2>
        <p className="note">
          {perSecond === 0 ? 'Nothing to send: raise a lane.'
            : `${perSecond}/s for ${load.seconds} s, ${(perSecond * load.seconds).toLocaleString('en')} messages.`}
          {sending && ' Changes apply right away.'}
        </p>
        <div className="presets" role="group" aria-label="Ready-made loads">
          {PRESETS.map((preset) => (
            <button key={preset.name} type="button" aria-pressed={same(preset.load, load)}
              onClick={() => onChange(preset.load)}>{preset.name}</button>
          ))}
        </div>
      </header>
      <div className="sliders">
        {RATES.map(({ lane, max, step }) => (
          <Slider key={lane} label={<span className={`tag ${lane}`}><i />{LANE_NAMES[lane]}</span>}
            value={load.perSecond[lane]} max={max} step={step} unit="/s"
            onCommit={(v) => onChange({ ...load, perSecond: { ...load.perSecond, [lane]: v } })} />
        ))}
        <Slider label="Length" value={load.seconds} min={10} max={60} step={5} unit=" s"
          onCommit={(seconds) => onChange({ ...load, seconds })} />
      </div>
    </section>
  );
}

const same = (a: Load, b: Load) => a.seconds === b.seconds
  && RATES.every(({ lane }) => a.perSecond[lane] === b.perSecond[lane]);
