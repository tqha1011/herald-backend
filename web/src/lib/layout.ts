import type { Lane, Station } from './board';

/**
 * Where everything is on the stage, in pixels. The canvas and the HTML labels both read it.
 *
 * <p>Places are written as (u, v): u runs along the flow, v across it. A wide stage flows left to right,
 * a narrow one top to bottom.
 */
export interface Point {
  x: number;
  y: number;
}

export type NodeName = 'worker' | 'primary' | 'secondary' | 'retry' | 'dead';

export interface StageLayout {
  width: number;
  height: number;
  vertical: boolean;
  lanes: Record<Lane, { start: Point; end: Point; rows: number }>;
  nodes: Record<NodeName, Point & { r: number }>;
  merge: Point;
  exit: Point;
}

const GAP = 11;
const ROW_GAP = 10;
const SAMPLES = 22;

const ROWS: Record<Lane, number> = { OTP: 1, TXN: 3, MARKETING: 5 };

type Uv = [u: number, v: number];

const WIDE = {
  laneStart: 0, laneEnd: 0.33,
  lanes: { OTP: 0.24, TXN: 0.46, MARKETING: 0.7 } as Record<Lane, number>,
  worker: [0.475, 0.46] as Uv, primary: [0.675, 0.27] as Uv, secondary: [0.675, 0.62] as Uv,
  retry: [0.475, 0.77] as Uv, dead: [0.86, 0.77] as Uv,
  merge: [0.84, 0.46] as Uv, exit: [1.05, 0.46] as Uv,
};

const NARROW = {
  laneStart: 0.12, laneEnd: 0.31,
  lanes: { OTP: 0.17, TXN: 0.5, MARKETING: 0.83 } as Record<Lane, number>,
  worker: [0.42, 0.5] as Uv, primary: [0.74, 0.25] as Uv, secondary: [0.74, 0.75] as Uv,
  retry: [0.42, 0.88] as Uv, dead: [0.89, 0.88] as Uv,
  merge: [0.87, 0.5] as Uv, exit: [1.05, 0.5] as Uv,
};

export function stageLayout(width: number, height: number): StageLayout {
  const vertical = width < 820;
  const spec = vertical ? NARROW : WIDE;
  const at = ([u, v]: Uv): Point => (vertical ? { x: v * width, y: u * height } : { x: u * width, y: v * height });
  const r = Math.max(26, Math.min(44, Math.min(width, height) * 0.068));
  const lane = (name: Lane) => ({
    start: at([spec.laneStart, spec.lanes[name]]),
    end: at([spec.laneEnd, spec.lanes[name]]),
    rows: ROWS[name],
  });
  return {
    width,
    height,
    vertical,
    lanes: { OTP: lane('OTP'), TXN: lane('TXN'), MARKETING: lane('MARKETING') },
    nodes: {
      worker: { ...at(spec.worker), r },
      primary: { ...at(spec.primary), r },
      secondary: { ...at(spec.secondary), r },
      retry: { ...at(spec.retry), r: r * 0.72 },
      dead: { ...at(spec.dead), r: r * 0.5 },
    },
    merge: at(spec.merge),
    exit: at(spec.exit),
  };
}

/** Strands sit either side of the lane's centre line: 0, 1, -1, 2, -2. */
export function strandOffset(row: number): number {
  return Math.ceil(row / 2) * (row % 2 === 1 ? 1 : -1) * ROW_GAP;
}

/** How many messages can wait on one strand. */
export function capacity(layout: StageLayout, lane: Lane): number {
  const { start, end } = layout.lanes[lane];
  return Math.floor(Math.hypot(end.x - start.x, end.y - start.y) / GAP);
}

/** The nth place on a strand, counted from the worker, or null when the strand is full. */
export function queueSlot(layout: StageLayout, lane: Lane, row: number, place: number): Point | null {
  if (place >= capacity(layout, lane)) return null;
  const { end } = layout.lanes[lane];
  const back = place * GAP;
  const across = strandOffset(row);
  return layout.vertical ? { x: end.x + across, y: end.y - back } : { x: end.x - back, y: end.y + across };
}

/** Sunflower packing: any number of messages fills a node evenly from its centre. */
export function clusterSlot(node: Point & { r: number }, index: number, spin: number): Point {
  const radius = Math.min(node.r * 0.78, 5.6 * Math.sqrt(index + 0.4));
  const angle = index * 2.39996 + spin;
  return { x: node.x + Math.cos(angle) * radius, y: node.y + Math.sin(angle) * radius };
}

export function curve(layout: StageLayout, a: Point, b: Point, across = false): Point[] {
  const sideways = layout.vertical !== across;
  const bend = sideways ? (b.y - a.y) * 0.5 : (b.x - a.x) * 0.5;
  const p1 = sideways ? { x: a.x, y: a.y + bend } : { x: a.x + bend, y: a.y };
  const p2 = sideways ? { x: b.x, y: b.y - bend } : { x: b.x - bend, y: b.y };
  return bezier(a, p1, p2, b);
}

export function bezier(a: Point, p1: Point, p2: Point, b: Point): Point[] {
  return Array.from({ length: SAMPLES + 1 }, (_, i) => {
    const t = i / SAMPLES;
    const k = 1 - t;
    const c0 = k * k * k;
    const c1 = 3 * k * k * t;
    const c2 = 3 * k * t * t;
    const c3 = t * t * t;
    return {
      x: c0 * a.x + c1 * p1.x + c2 * p2.x + c3 * b.x,
      y: c0 * a.y + c1 * p1.y + c2 * p2.y + c3 * b.y,
    };
  });
}

/** The line a message follows from {@code start} to its next station, along the rails that are drawn. */
export function route(layout: StageLayout, lane: Lane, from: Station, to: Station, start: Point): Point[] {
  const { nodes, merge, exit, lanes, vertical } = layout;
  if (to === 'queue') return [start, lanes[lane].end];
  if (to === 'sent') return [...curve(layout, start, merge), exit];
  if (to === 'dead' || to === 'expired') return curve(layout, start, nodes.dead);
  if (from === 'queue') {
    // Along its own strand to the end of the lane, and only then towards the worker.
    const end = lanes[lane].end;
    const corner = vertical ? { x: start.x, y: Math.max(start.y, end.y) } : { x: Math.max(start.x, end.x), y: start.y };
    return [start, ...curve(layout, corner, nodes[to])];
  }
  return curve(layout, start, nodes[to], to === 'retry' || from === 'retry');
}
