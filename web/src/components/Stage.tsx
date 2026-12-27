import { Check, CirclePause, RotateCw, ScissorsLineDashed, TriangleAlert, type LucideIcon } from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import {
  useEffect, useImperativeHandle, useLayoutEffect, useRef, useState, type CSSProperties, type MouseEvent, type ReactNode, type Ref,
} from 'react';
import { LANES, percentile, type Board, type Lane, type ProviderName, type Station } from '../lib/board';
import { duration } from '../lib/format';
import { strandOffset, type Point, type StageLayout } from '../lib/layout';
import { providerStatus, type ProviderStatus } from '../lib/provider';
import { Stage as Renderer } from '../lib/stage';
import { Count } from './Count';

export interface StageHandle {
  /** Makes the next messages of these lanes fly out of an element. */
  launch: (lanes: Lane[], from: Element) => void;
}

export const LANE_NAMES: Record<Lane, string> = { OTP: 'OTP', TXN: 'TXN', MARKETING: 'Marketing' };

const ICONS: Record<ProviderStatus['label'], LucideIcon> = {
  'No calls yet': CirclePause, Standby: CirclePause, Healthy: Check, 'Taking over': Check,
  Testing: RotateCw, Failing: TriangleAlert, 'Cut off': ScissorsLineDashed,
};

interface Props {
  ref: Ref<StageHandle>;
  board: Board;
  now: number;
  broken: Record<ProviderName, boolean>;
  onBreak: (provider: ProviderName, broken: boolean) => void;
  onSelect: (id: string) => void;
  children: ReactNode;
}

export function Stage({ ref, board, now, broken, onBreak, onSelect, children }: Props) {
  const box = useRef<HTMLDivElement>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const renderer = useRef<Renderer | null>(null);
  const [layout, setLayout] = useState<StageLayout | null>(null);

  useLayoutEffect(() => {
    const stage = new Renderer(canvas.current!);
    renderer.current = stage;
    const observer = new ResizeObserver(([entry]) => {
      const { width, height } = entry!.contentRect;
      setLayout(stage.resize(width, height));
    });
    observer.observe(box.current!);
    return () => {
      observer.disconnect();
      stage.destroy();
    };
  }, []);

  useEffect(() => renderer.current?.sync(board), [board]);

  useImperativeHandle(ref, () => ({
    launch(lanes, from) {
      const a = from.getBoundingClientRect();
      const b = box.current!.getBoundingClientRect();
      renderer.current?.launchFrom(lanes, { x: a.left + a.width / 2 - b.left, y: a.top - b.top });
    },
  }), []);

  const point = (event: MouseEvent): Point => {
    const { left, top } = canvas.current!.getBoundingClientRect();
    return { x: event.clientX - left, y: event.clientY - top };
  };

  const count = (...stations: Station[]) => {
    let n = 0;
    for (const message of board.messages.values()) if (stations.includes(message.shown)) n += 1;
    return n;
  };
  const waiting = (lane: Lane) => {
    let n = 0;
    for (const message of board.messages.values()) if (message.shown === 'queue' && message.lane === lane) n += 1;
    return n;
  };
  const sent = board.sent.OTP + board.sent.TXN + board.sent.MARKETING;
  // Beside its node, a label would run into the next one or off the edge.
  const tight = layout !== null && layout.width < 1180;
  const lastOtp = board.samples.findLast((sample) => sample.lane === 'OTP');

  return (
    <section className="stage" aria-label="Where every message is">
      <div className="stage-box" ref={box}>
        <canvas
          ref={canvas}
          aria-hidden="true"
          onPointerMove={(e) => {
            const id = renderer.current?.hit(point(e)) ?? null;
            renderer.current?.hover(id);
            e.currentTarget.style.cursor = id ? 'pointer' : '';
          }}
          onPointerLeave={() => renderer.current?.hover(null)}
          onClick={(e) => {
            const id = renderer.current?.hit(point(e));
            if (id) onSelect(id);
          }}
        />
        {layout && (
          <>
            {LANES.map((lane, i) => {
              const { start, end, rows } = layout.lanes[lane];
              const half = Math.abs(strandOffset(rows - 1));
              const p95 = percentile(board.latencies[lane], 0.95);
              return (
                <Label key={lane} order={i} className={`lane-label ${lane}`}
                  style={layout.vertical
                    ? { left: end.x, top: start.y - 14, translate: '-50% -100%' }
                    : { left: 'var(--gutter)', top: end.y - half - 12, translate: '0 -100%' }}>
                  <h3><i />{LANE_NAMES[lane]}</h3>
                  {p95 !== null && (
                    <p className="big"><Count value={p95} format={duration} /> <small>p95</small></p>
                  )}
                  <p><Count value={waiting(lane)} /> waiting</p>
                </Label>
              );
            })}

            <Label order={3} className="node-label" style={above(layout.nodes.worker, 18)}>
              <h3>Workers</h3>
              <p><Count value={count('worker')} /> in hand</p>
            </Label>

            {(['primary', 'secondary'] as const).map((name, i) => {
              const status = providerStatus(board, name, broken[name], now);
              const Icon = ICONS[status.label];
              const place = name === 'primary' || layout.vertical
                ? above(layout.nodes[name], 24) : below(layout.nodes[name], 24);
              return (
                <Label key={name} order={4 + i} className="node-label provider" style={place}>
                  <h3>
                    {name === 'primary' ? 'Primary' : 'Secondary'}
                    <span className={`state ${status.tone}`} role="status"><Icon size={14} aria-hidden="true" />{status.label}</span>
                  </h3>
                  <p>{status.detail}</p>
                  <button type="button" aria-pressed={broken[name]} onClick={() => onBreak(name, !broken[name])}>
                    {broken[name] ? 'Repair' : 'Break'}
                  </button>
                </Label>
              );
            })}

            {(['primary', 'secondary'] as const).map((name) => {
              const { label, tone, secondsLeft } = providerStatus(board, name, broken[name], now);
              const Icon = ICONS[label];
              const { x, y } = layout.nodes[name];
              return (
                <div key={name} className={`core ${tone}`} style={{ left: x, top: y }} aria-hidden="true">
                  <AnimatePresence mode="popLayout" initial={false}>
                    <motion.span key={label} initial={{ opacity: 0, scale: 0.6 }} animate={{ opacity: 1, scale: 1 }}
                      exit={{ opacity: 0, scale: 0.6, transition: { duration: 0.12 } }}
                      transition={{ type: 'spring', visualDuration: 0.3, bounce: 0.2 }}>
                      {secondsLeft ? secondsLeft : <Icon size={26} />}
                    </motion.span>
                  </AnimatePresence>
                </div>
              );
            })}

            <Label order={6} className="node-label" style={layout.vertical
              ? cornered(layout.nodes.retry, 14)
              : tight ? before(layout, layout.nodes.retry, 18) : beside(layout.nodes.retry, 22)}>
              <h3>Retry loop</h3>
              <p><Count value={count('retry')} /> waiting</p>
            </Label>
            <Label order={7} className="node-label" style={layout.vertical || tight
              ? cornered(layout.nodes.dead, 10) : beside(layout.nodes.dead, 14)}>
              <h3>Dead or expired</h3>
              <p><Count value={board.failed.OTP + board.failed.TXN + board.failed.MARKETING} /></p>
            </Label>

            <Label order={8} className="sent-label" style={layout.vertical
              ? { left: 16, top: layout.merge.y - 40 }
              : { right: 'var(--gutter)', top: layout.merge.y - 14, translate: '0 -100%' }}>
              <h3>Accepted by a provider</h3>
              <p className="total"><Count value={sent} /></p>
            </Label>
            <div className="last-otp" style={layout.vertical
              ? { left: 16, top: layout.merge.y + 44 } : { right: 'var(--gutter)', top: layout.merge.y + 16 }}>
              <AnimatePresence mode="popLayout" initial={false}>
                {lastOtp && (
                  <motion.p key={lastOtp.id} initial={{ opacity: 0, x: -40 }} animate={{ opacity: 1, x: 0 }}
                    exit={{ opacity: 0, y: 14, transition: { duration: 0.15 } }}
                    transition={{ type: 'spring', visualDuration: 0.35, bounce: 0.2 }}>
                    OTP in <strong>{duration(lastOtp.ms)}</strong>
                  </motion.p>
                )}
              </AnimatePresence>
            </div>
          </>
        )}
      </div>
      {children}
    </section>
  );
}

type Node = Point & { r: number };
const above = (node: Node, gap: number): CSSProperties =>
  ({ left: node.x, top: node.y - node.r - gap, translate: '-50% -100%', textAlign: 'center' });
const below = (node: Node, gap: number): CSSProperties =>
  ({ left: node.x, top: node.y + node.r + gap, translate: '-50% 0', textAlign: 'center' });
const beside = (node: Node, gap: number): CSSProperties =>
  ({ left: node.x + node.r + gap, top: node.y, translate: '0 -50%' });
const before = (layout: StageLayout, node: Node, gap: number): CSSProperties =>
  ({ right: layout.width - node.x + node.r + gap, top: node.y, translate: '0 -50%', textAlign: 'right' });
const cornered = (node: Node, gap: number): CSSProperties =>
  ({ right: 'var(--gutter)', top: node.y + node.r + gap, textAlign: 'right' });

/** Labels arrive after the rails that lead to them. */
function Label({ order, className, style, children }: {
  order: number; className: string; style: CSSProperties; children: ReactNode;
}) {
  return (
    <motion.div className={`label ${className}`} style={style} initial={{ opacity: 0 }} animate={{ opacity: 1 }}
      transition={{ duration: 0.35, delay: 0.15 + order * 0.09 }}>
      {children}
    </motion.div>
  );
}
