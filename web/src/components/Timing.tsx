import { useEffect, useRef, useState } from 'react';
import { LANES, percentile, type Board, type Sample } from '../lib/board';
import { duration } from '../lib/format';
import { LANE_NAMES } from './Stage';

const WINDOW_MS = 60_000;
const MIN_MS = 10;
const MAX_MS = 100_000;
const PAD = { left: 46, right: 12, top: 10, bottom: 24 };

/** Accepted to sent. One dot per message: the proof that OTP does not wait behind marketing. */
export function Timing({ board }: { board: Board }) {
  const otp = percentile(board.latencies.OTP, 0.95);
  const marketing = percentile(board.latencies.MARKETING, 0.95);
  const faster = otp && marketing ? marketing / otp : 0;

  return (
    <section className="panel timing" aria-labelledby="timing-title">
      <header>
        <h2 id="timing-title">
          {faster >= 1.5 ? `OTP is ${faster.toFixed(faster < 10 ? 1 : 0)}× faster than marketing` : 'Time to send'}
        </h2>
        <p className="note">Accepted to sent, p95 of the last 300 per lane, by the server's clock.</p>
      </header>
      <Scatter samples={board.samples} />
      <table>
        <thead>
          <tr>
            <th scope="col">Lane</th><th scope="col">p50</th><th scope="col">p95</th>
            <th scope="col">Sent</th><th scope="col">Failed</th>
          </tr>
        </thead>
        <tbody>
          {LANES.map((lane) => (
            <tr key={lane} className={lane}>
              <th scope="row"><i />{LANE_NAMES[lane]}</th>
              <td>{duration(percentile(board.latencies[lane], 0.5))}</td>
              <td>{duration(percentile(board.latencies[lane], 0.95))}</td>
              <td>{board.sent[lane]}</td>
              <td>{board.failed[lane]}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}

function Scatter({ samples }: { samples: Sample[] }) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const [tip, setTip] = useState<{ x: number; y: number; sample: Sample } | null>(null);
  const [size, setSize] = useState({ width: 0, height: 0 });
  const latest = useRef(samples);
  latest.current = samples;
  const newest = samples.at(-1);
  const live = newest !== undefined && Date.now() - newest.seenAt < WINDOW_MS;

  const place = (sample: Sample, now: number) => {
    const wide = size.width - PAD.left - PAD.right;
    return {
      x: PAD.left + wide * (1 - (now - sample.seenAt) / WINDOW_MS),
      y: scaleY(sample.ms, size.height),
    };
  };

  useEffect(() => {
    const observer = new ResizeObserver(([entry]) => {
      const { width, height } = entry!.contentRect;
      setSize({ width, height });
    });
    observer.observe(canvas.current!);
    return () => observer.disconnect();
  }, []);

  useEffect(() => {
    if (size.width === 0) return;
    const element = canvas.current!;
    const ratio = Math.min(devicePixelRatio || 1, 2);
    element.width = Math.round(size.width * ratio);
    element.height = Math.round(size.height * ratio);
    const ctx = element.getContext('2d')!;
    const css = getComputedStyle(document.documentElement);
    const read = (name: string) => css.getPropertyValue(name).trim();
    const colors = { OTP: read('--otp'), TXN: read('--txn'), MARKETING: read('--mkt') };
    const line = read('--line');
    const muted = read('--muted');
    const still = matchMedia('(prefers-reduced-motion: reduce)').matches;
    const dots = { OTP: dot(colors.OTP, 4, ratio), TXN: dot(colors.TXN, 3, ratio), MARKETING: dot(colors.MARKETING, 3, ratio) };
    let seen = true;
    let timer: ReturnType<typeof setTimeout>;
    const watcher = new IntersectionObserver(([entry]) => void (seen = entry!.isIntersecting));
    watcher.observe(element);

    const draw = () => {
      const now = Date.now();
      // The dots drift a few pixels a second, so more pictures than this would show nothing new.
      timer = setTimeout(draw, still ? 1000 : 66);
      if (!seen) return;
      ctx.setTransform(ratio, 0, 0, ratio, 0, 0);
      ctx.clearRect(0, 0, size.width, size.height);
      ctx.font = '12px "Archivo Variable", sans-serif';
      ctx.textBaseline = 'middle';
      ctx.lineWidth = 1;
      for (const ms of [100, 1000, 10_000]) {
        const y = Math.round(scaleY(ms, size.height)) + 0.5;
        ctx.strokeStyle = line;
        ctx.beginPath();
        ctx.moveTo(PAD.left, y);
        ctx.lineTo(size.width - PAD.right, y);
        ctx.stroke();
        ctx.fillStyle = muted;
        ctx.textAlign = 'right';
        ctx.fillText(ms < 1000 ? `${ms} ms` : `${ms / 1000} s`, PAD.left - 8, y);
      }
      ctx.fillText('now', size.width - PAD.right, size.height - 8);
      ctx.textAlign = 'left';
      ctx.fillText('1 min ago', PAD.left, size.height - 8);

      for (let i = LANES.length - 1; i >= 0; i--) {
        const lane = LANES[i]!;
        for (const sample of latest.current) {
          const age = now - sample.seenAt;
          if (sample.lane !== lane || age > WINDOW_MS) continue;
          const { x, y } = place(sample, now);
          const born = still ? 1 : Math.min(1, age / 250);
          const half = (dots[lane].width / ratio / 2) * (1 + (1 - born) * 1.6);
          ctx.globalAlpha = 0.35 + 0.65 * born;
          ctx.drawImage(dots[lane], x - half, y - half, half * 2, half * 2);
          ctx.globalAlpha = 1;
        }
      }
      if (!live) clearTimeout(timer);
    };
    draw();
    return () => {
      watcher.disconnect();
      clearTimeout(timer);
    };
  }, [live, size]);

  return (
    <div className="scatter">
      <canvas ref={canvas} role="img" aria-label="Time to send of every message in the last minute. The table below has the numbers."
        onPointerLeave={() => setTip(null)}
        onPointerMove={(e) => {
          const { left, top } = e.currentTarget.getBoundingClientRect();
          const now = Date.now();
          let best: typeof tip = null;
          let nearest = 20;
          for (const sample of samples) {
            if (now - sample.seenAt > WINDOW_MS) continue;
            const { x, y } = place(sample, now);
            const distance = Math.hypot(x - (e.clientX - left), y - (e.clientY - top));
            if (distance < nearest) {
              nearest = distance;
              best = { x, y, sample };
            }
          }
          setTip(best);
        }} />
      {!live && <p className="note empty">Send something: each message becomes a dot here.</p>}
      {tip && (
        <div className="tip" style={{ left: Math.min(tip.x, size.width - 70), top: tip.y }}>
          <strong>{duration(tip.sample.ms)}</strong> {LANE_NAMES[tip.sample.lane]}
        </div>
      )}
    </div>
  );
}

/** Drawn once and stamped: a rush hour puts thousands of dots on the chart. */
function dot(color: string, r: number, ratio: number): HTMLCanvasElement {
  const canvas = document.createElement('canvas');
  const side = Math.ceil((r + 1) * 2 * ratio);
  canvas.width = canvas.height = side;
  const ctx = canvas.getContext('2d')!;
  ctx.beginPath();
  ctx.arc(side / 2, side / 2, r * ratio, 0, Math.PI * 2);
  ctx.fillStyle = color;
  ctx.fill();
  return canvas;
}

function scaleY(ms: number, height: number): number {
  const t = Math.log(Math.max(MIN_MS, Math.min(MAX_MS, ms)) / MIN_MS) / Math.log(MAX_MS / MIN_MS);
  return PAD.top + (height - PAD.top - PAD.bottom) * (1 - t);
}
