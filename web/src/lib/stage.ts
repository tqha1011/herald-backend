import { BREAKER_WAIT_MS, LANES, type Board, type Lane, type Message, type ProviderName, type Station } from './board';
import {
  bezier, capacity, clusterSlot, curve, queueSlot, route, stageLayout, strandOffset, type NodeName, type Point, type StageLayout,
} from './layout';

/** Draws the messages as lights running on rails. React owns the labels; this owns every moving thing. */

interface Route {
  points: Point[];
  /** Distance from the first point, per point. */
  at: number[];
}

interface Sprite {
  id: string;
  lane: Lane;
  station: Station;
  x: number;
  y: number;
  route: Route | null;
  s: number;
  speed: number;
  /** A little faster or slower than the others, so a group spreads out instead of moving as one blob. */
  pace: number;
  /** The strand it waits on. It keeps it, so a queue moves forward and never shuffles sideways. */
  row: number;
  slot: number;
  leaving: boolean;
}

interface Shock {
  x: number;
  y: number;
  from: number;
  to: number;
  age: number;
  life: number;
  color: string;
}

interface Colors {
  bg: string;
  surface: string;
  line: string;
  ink: string;
  bad: string;
  lanes: Record<Lane, string>;
}

const TICKS = 20;
const TICK = (Math.PI * 2) / TICKS;
const TAIL_PARTS: Record<Lane, number> = { OTP: 24, TXN: 9, MARKETING: 6 };
const SIZE: Record<Lane, number> = { OTP: 4.6, TXN: 3, MARKETING: 2.5 };
const INTRO_MS = 1300;
const NODES: NodeName[] = ['worker', 'primary', 'secondary', 'retry', 'dead'];
const PROVIDERS: ProviderName[] = ['primary', 'secondary'];

export class Stage {
  layout: StageLayout;
  private readonly ctx: CanvasRenderingContext2D;
  private readonly rails = document.createElement('canvas');
  private readonly sprites = new Map<string, Sprite>();
  private readonly colors: Colors;
  private readonly glow: Record<Lane, HTMLCanvasElement>;
  private readonly still = matchMedia('(prefers-reduced-motion: reduce)');
  private readonly wheel: Record<ProviderName, number> = { primary: 0, secondary: 0 };
  private readonly launch: Partial<Record<Lane, { from: Point; until: number }>> = {};
  private shocks: Shock[] = [];
  private board: Board | null = null;
  private hovered: string | null = null;
  private ratio = 1;
  private raf = 0;
  private last = 0;
  /** How recently each provider answered: 1 now, fading to 0. */
  private readonly heat: Record<ProviderName, { ok: number; bad: number }> = {
    primary: { ok: 0, bad: 0 }, secondary: { ok: 0, bad: 0 },
  };
  private spin = 0;
  private intro = 0;

  constructor(private readonly canvas: HTMLCanvasElement) {
    this.ctx = canvas.getContext('2d')!;
    const css = getComputedStyle(document.documentElement);
    const read = (name: string) => css.getPropertyValue(name).trim();
    this.colors = {
      bg: read('--bg'), surface: read('--surface'), line: read('--line'), ink: read('--ink'), bad: read('--bad'),
      lanes: { OTP: read('--otp'), TXN: read('--txn'), MARKETING: read('--mkt') },
    };
    this.glow = {
      OTP: glow(this.colors.lanes.OTP), TXN: glow(this.colors.lanes.TXN), MARKETING: glow(this.colors.lanes.MARKETING),
    };
    this.layout = stageLayout(1, 1);
  }

  resize(width: number, height: number, vertical: boolean): StageLayout {
    this.ratio = Math.min(devicePixelRatio || 1, 2);
    this.layout = stageLayout(width, height, vertical);
    for (const canvas of [this.canvas, this.rails]) {
      canvas.width = Math.round(width * this.ratio);
      canvas.height = Math.round(height * this.ratio);
    }
    this.drawRails();
    // Routes were drawn for the old size, so everything goes straight to its new place.
    for (const sprite of this.sprites.values()) {
      sprite.route = null;
      if (sprite.leaving) this.sprites.delete(sprite.id);
    }
    this.wake();
    return this.layout;
  }

  /** New messages of these lanes fly in from {@code from}, so a click visibly causes them. */
  launchFrom(lanes: Lane[], from: Point, forMs: number): void {
    const inside = from.x >= 0 && from.x <= this.layout.width && from.y >= 0 && from.y <= this.layout.height;
    for (const lane of lanes) {
      if (inside) this.launch[lane] = { from, until: performance.now() + forMs };
      else delete this.launch[lane];
    }
  }

  sync(board: Board): void {
    const previous = this.board;
    this.board = board;
    const counts = new Map<string, number>();
    this.balance();

    for (const message of board.messages.values()) {
      const gone = message.shown === 'sent';
      let sprite = this.sprites.get(message.id);
      if (!sprite) {
        if (gone) continue;
        sprite = this.enter(message);
      } else if (sprite.station !== message.shown) {
        this.send(sprite, message.shown);
      }
      if (gone) continue;
      const key = message.shown === 'queue' ? `${message.lane}${sprite.row}` : message.shown === 'expired' ? 'dead' : message.shown;
      const slot = counts.get(key) ?? 0;
      sprite.slot = slot;
      counts.set(key, slot + 1);
    }
    for (const [id, sprite] of this.sprites) {
      if (!sprite.leaving && !board.messages.has(id)) this.sprites.delete(id);
    }

    if (previous) {
      for (const name of PROVIDERS) {
        const fresh = board.providers[name].calls - previous.providers[name].calls;
        // A cleared board counts from zero again.
        if (fresh < 0) this.wheel[name] = 0;
        if (fresh > 0) {
          const failed = board.providers[name].recent.slice(-fresh).includes(false);
          this.heat[name][failed ? 'bad' : 'ok'] = 1;
          this.shock(name, failed);
        }
      }
    }
    this.wake();
  }

  /** The message nearest to a point, if one is close enough to have been meant. */
  hit(point: Point): string | null {
    let best: string | null = null;
    let nearest = 16;
    for (const sprite of this.sprites.values()) {
      const distance = Math.hypot(sprite.x - point.x, sprite.y - point.y);
      if (distance < nearest) {
        nearest = distance;
        best = sprite.id;
      }
    }
    return best;
  }

  hover(id: string | null): void {
    if (id === this.hovered) return;
    this.hovered = id;
    this.wake();
  }

  destroy(): void {
    cancelAnimationFrame(this.raf);
    this.raf = 0;
  }

  private enter(message: Message): Sprite {
    const { layout } = this;
    const { lane, shown } = message;
    const start = layout.lanes[lane].start;
    const sprite: Sprite = {
      id: message.id, lane, station: shown, x: start.x, y: start.y, route: null, s: 0, speed: 0,
      pace: 0.8 + Math.random() * 0.4,
      row: this.shortestRow(lane), slot: 0, leaving: false,
    };
    this.sprites.set(message.id, sprite);
    const origin = this.launch[lane];
    if (this.still.matches) {
      sprite.x = -100;
    } else if (origin && performance.now() < origin.until) {
      const { from } = origin;
      const end = layout.lanes[lane].end;
      const scatter = (Math.random() - 0.5) * (lane === 'OTP' ? 60 : 260);
      sprite.x = from.x;
      sprite.y = from.y;
      // A full lane is joined at its far end, out of sight, not in the middle of the queue.
      const full = this.rowLoad[lane][sprite.row]! > capacity(layout, lane);
      const aim = full && !layout.vertical ? { x: -20, y: end.y } : { x: start.x + (end.x - start.x) * 0.35, y: end.y };
      this.follow(sprite, bezier(from, { x: from.x + scatter, y: from.y - 190 + scatter * 0.3 },
        { x: aim.x + (full ? 260 : -260), y: aim.y + scatter * 0.4 }, aim));
      sprite.speed = 300 + Math.random() * 500;
    } else {
      sprite.x = layout.vertical ? start.x : -20;
      this.follow(sprite, [{ x: sprite.x, y: sprite.y }, layout.lanes[lane].end]);
    }
    return sprite;
  }

  private readonly rowLoad: Record<Lane, number[]> = { OTP: [], TXN: [], MARKETING: [] };

  private balance(): void {
    for (const lane of LANES) this.rowLoad[lane] = Array(this.layout.lanes[lane].rows).fill(0);
    for (const sprite of this.sprites.values()) {
      if (sprite.station === 'queue') this.rowLoad[sprite.lane][sprite.row]! += 1;
    }
  }

  private shortestRow(lane: Lane): number {
    const load = this.rowLoad[lane];
    const row = load.indexOf(Math.min(...load));
    load[row]! += 1;
    return row;
  }

  private send(sprite: Sprite, to: Station): void {
    const from = sprite.station;
    sprite.station = to;
    sprite.leaving = to === 'sent';
    if (this.still.matches) {
      if (sprite.leaving) this.sprites.delete(sprite.id);
      sprite.route = null;
      return;
    }
    // Still running to the last stop: add the new leg behind the rest, so it passes through without a jump.
    const end = sprite.route?.points.at(-1);
    this.follow(sprite, route(this.layout, sprite.lane, from, to, end ?? { x: sprite.x, y: sprite.y }));
  }

  private follow(sprite: Sprite, points: Point[]): void {
    if (!sprite.route) {
      sprite.route = { points: [], at: [] };
      sprite.s = 0;
    }
    const { points: known, at } = sprite.route;
    for (const point of points) {
      const last = known.at(-1);
      const step = last ? Math.hypot(point.x - last.x, point.y - last.y) : 0;
      if (last && step === 0) continue;
      known.push(point);
      at.push((at.at(-1) ?? 0) + step);
    }
  }

  private shock(name: NodeName, failed: boolean): void {
    if (this.still.matches) return;
    const node = this.layout.nodes[name];
    if (this.shocks.some((s) => s.x === node.x && s.y === node.y && s.age < 140)) return;
    this.shocks.push({
      x: node.x, y: node.y, from: node.r, to: node.r * (failed ? 2.5 : 1.7), age: 0, life: failed ? 700 : 480,
      color: failed ? this.colors.bad : this.colors.ink,
    });
  }

  private wake(): void {
    if (this.raf) return;
    this.last = performance.now();
    this.raf = requestAnimationFrame(this.frame);
  }

  private readonly frame = (now: number): void => {
    const dt = Math.min(0.05, Math.max(0, now - this.last) / 1000);
    this.last = now;
    const moving = this.move(dt);
    this.draw();
    // An idle stage costs nothing: the next event or hover starts the loop again.
    this.raf = moving ? requestAnimationFrame(this.frame) : 0;
  };

  private move(dt: number): boolean {
    const { layout, still } = this;
    let moving = false;

    if (this.intro < 1) {
      this.intro = still.matches ? 1 : Math.min(1, this.intro + (dt * 1000) / INTRO_MS);
      moving = true;
    }

    const settle = still.matches ? 1 : 1 - Math.exp(-dt * 9);
    let spinning = false;
    for (const sprite of this.sprites.values()) {
      if (sprite.route) {
        const length = sprite.route.at.at(-1)!;
        const wanted = sprite.pace * Math.max(420, Math.min(2200, (length - sprite.s) / 0.15));
        sprite.speed += (wanted - sprite.speed) * Math.min(1, dt * 10);
        sprite.s += sprite.speed * dt;
        moving = true;
        if (sprite.s < length) {
          const point = pointAt(sprite.route, sprite.s);
          sprite.x = point.x;
          sprite.y = point.y;
          continue;
        }
        const end = sprite.route.points.at(-1)!;
        sprite.x = end.x;
        sprite.y = end.y;
        sprite.route = null;
        sprite.speed = 0;
        if (sprite.leaving) {
          this.sprites.delete(sprite.id);
          continue;
        }
      }
      const slot = this.slot(sprite);
      const dx = slot.x - sprite.x;
      const dy = slot.y - sprite.y;
      sprite.x += dx * settle;
      sprite.y += dy * settle;
      if (Math.abs(dx) + Math.abs(dy) > 0.2) moving = true;
      if (sprite.station !== 'queue' && sprite.station !== 'dead' && sprite.station !== 'expired') spinning = true;
    }

    if (spinning && !still.matches) {
      this.spin += dt * 1.1;
      moving = true;
    }
    for (const name of PROVIDERS) {
      const calls = this.board?.providers[name].calls ?? 0;
      // A burst turns the wheel at most three ticks behind, or old and new ticks would overlap.
      this.wheel[name] = Math.max(this.wheel[name], calls - 3);
      const left = calls - this.wheel[name];
      this.wheel[name] = left < 0.01 ? calls : this.wheel[name] + left * settle;
      if (left >= 0.01 || this.waiting(name) > 0) moving = true;
      const heat = this.heat[name];
      heat.ok = cool(heat.ok, dt);
      heat.bad = cool(heat.bad, dt);
      if (heat.ok + heat.bad > 0) moving = true;
    }
    for (const shock of this.shocks) shock.age += dt * 1000;
    this.shocks = this.shocks.filter((shock) => shock.age < shock.life);
    return moving || this.shocks.length > 0 || (layout.width > 1 && this.intro < 1);
  }

  private slot(sprite: Sprite): Point {
    const { layout } = this;
    if (sprite.station === 'queue') {
      // The lane is full: the rest wait out of sight, where the lane begins.
      return queueSlot(layout, sprite.lane, sprite.row, sprite.slot)
        ?? (layout.vertical ? layout.lanes[sprite.lane].start : { x: -20, y: layout.lanes[sprite.lane].start.y });
    }
    if (sprite.station === 'retry') {
      const { x, y, r } = layout.nodes.retry;
      const angle = this.spin * 0.9 + sprite.slot * 0.42;
      const ring = r + Math.floor(sprite.slot / 15) * 7;
      return { x: x + Math.cos(angle) * ring, y: y + Math.sin(angle) * ring };
    }
    if (sprite.station === 'dead' || sprite.station === 'expired') return clusterSlot(layout.nodes.dead, sprite.slot, 0);
    if (sprite.station === 'sent') return layout.exit;
    return clusterSlot(layout.nodes[sprite.station], sprite.slot, this.spin);
  }

  /** The rails never change between resizes, so they are drawn once. */
  private drawRails(): void {
    const { layout, colors } = this;
    const { nodes, merge, exit, lanes } = layout;
    const ctx = this.rails.getContext('2d')!;
    ctx.setTransform(this.ratio, 0, 0, this.ratio, 0, 0);
    ctx.clearRect(0, 0, layout.width, layout.height);
    ctx.lineJoin = 'round';

    for (const lane of LANES) {
      const { start, end, rows } = lanes[lane];
      ctx.strokeStyle = colors.lanes[lane];
      ctx.lineWidth = 1;
      for (let row = 0; row < rows; row++) {
        const o = strandOffset(row);
        const a = layout.vertical ? { x: start.x + o, y: start.y } : { x: start.x, y: start.y + o };
        const b = layout.vertical ? { x: end.x + o, y: end.y } : { x: end.x, y: end.y + o };
        ctx.globalAlpha = lane === 'OTP' ? 0.55 : 0.3;
        trace(ctx, [a, ...curve(layout, b, nodes.worker)]);
      }
    }

    ctx.strokeStyle = colors.line;
    ctx.globalAlpha = 1;
    ctx.lineWidth = 2;
    for (const name of PROVIDERS) {
      trace(ctx, curve(layout, nodes.worker, nodes[name]));
      trace(ctx, curve(layout, nodes[name], merge));
    }
    trace(ctx, [merge, exit]);
    ctx.setLineDash([3, 6]);
    trace(ctx, curve(layout, nodes.worker, nodes.retry, true));
    ctx.setLineDash([]);
  }

  private draw(): void {
    const { ctx, layout, colors } = this;
    const { width, height } = layout;
    ctx.setTransform(this.ratio, 0, 0, this.ratio, 0, 0);
    ctx.clearRect(0, 0, width, height);

    // The first drawing runs along the rails, in the direction the messages will.
    const shown = 1 - (1 - this.intro) ** 3;
    ctx.save();
    ctx.beginPath();
    if (layout.vertical) ctx.rect(0, 0, width, height * shown);
    else ctx.rect(0, 0, width * shown, height);
    ctx.clip();
    ctx.drawImage(this.rails, 0, 0, width, height);
    this.drawRouteInUse();
    ctx.restore();

    for (const name of NODES) {
      const node = layout.nodes[name];
      const along = layout.vertical ? node.y / height : node.x / width;
      const grown = Math.max(0, Math.min(1, (shown - along) * 6));
      if (grown > 0) this.drawNode(name, 0.7 + 0.3 * grown, grown);
    }
    this.drawTails();
    this.drawHeads();

    for (const shock of this.shocks) {
      const t = shock.age / shock.life;
      ctx.globalAlpha = (1 - t) ** 2 * 0.8;
      ctx.strokeStyle = shock.color;
      ctx.lineWidth = 2.5 * (1 - t) + 0.5;
      circle(ctx, shock, shock.from + (shock.to - shock.from) * (1 - (1 - t) ** 3));
      ctx.stroke();
    }
    ctx.globalAlpha = 1;
    ctx.fillStyle = colors.ink;
  }

  private cutOff(name: ProviderName): boolean {
    return this.board?.providers[name].breaker === 'open';
  }

  /** Share of the wait before the next try that is left, or 0. */
  private waiting(name: ProviderName): number {
    const state = this.board?.providers[name];
    if (state?.breaker !== 'open' || state.openedAt === null) return 0;
    return Math.max(0, Math.min(1, 1 - (Date.now() - state.openedAt) / BREAKER_WAIT_MS));
  }

  /** Lights the way messages take now, and cuts the way they cannot. */
  private drawRouteInUse(): void {
    const { ctx, layout, colors } = this;
    for (const name of PROVIDERS) {
      const way = curve(layout, layout.nodes.worker, layout.nodes[name]);
      const cut = this.cutOff(name);
      // While primary is being tested, everything beyond the few tries still goes to secondary.
      const used = !cut && (name === 'primary' || (this.board?.providers.primary.breaker ?? 'closed') !== 'closed');
      if (!cut && !used) continue;
      ctx.strokeStyle = cut ? colors.bad : colors.ink;
      ctx.globalAlpha = cut ? 0.8 : 0.45;
      ctx.lineWidth = 2;
      if (cut) {
        ctx.setLineDash([4, 9]);
        trace(ctx, way);
        ctx.setLineDash([]);
        continue;
      }
      trace(ctx, way);
      trace(ctx, [...curve(layout, layout.nodes[name], layout.merge), layout.exit]);
    }
    ctx.globalAlpha = 1;
  }

  private drawNode(name: NodeName, scale: number, alpha: number): void {
    const { ctx, layout, colors, board } = this;
    const node = layout.nodes[name];
    const r = node.r * scale;
    ctx.globalAlpha = alpha;
    ctx.fillStyle = colors.surface;
    circle(ctx, node, r);
    if (name === 'retry' || name === 'dead') {
      ctx.fillStyle = colors.bg;
      ctx.fill();
      ctx.strokeStyle = colors.line;
      ctx.lineWidth = 1.5;
      ctx.setLineDash(name === 'retry' ? [3, 6] : []);
      ctx.stroke();
      ctx.setLineDash([]);
      ctx.globalAlpha = 1;
      return;
    }
    ctx.fill();
    if (name !== 'worker') {
      const heat = this.heat[name as ProviderName];
      this.drawHeat(node, r, colors.ink, heat.ok * 0.4);
      this.drawHeat(node, r, colors.bad, heat.bad * 0.75);
    }
    ctx.strokeStyle = colors.line;
    ctx.lineWidth = 1.5;
    circle(ctx, node, r);
    ctx.stroke();

    const wait = name === 'worker' ? 0 : this.waiting(name as ProviderName);
    if (wait > 0) {
      ctx.strokeStyle = colors.bad;
      ctx.lineWidth = 3;
      ctx.beginPath();
      ctx.arc(node.x, node.y, r - 5, -Math.PI / 2, -Math.PI / 2 + wait * Math.PI * 2);
      ctx.stroke();
    }

    if (name === 'worker') {
      // Three jaws, turning while there is work in hand.
      ctx.strokeStyle = colors.ink;
      ctx.lineWidth = 3;
      for (let i = 0; i < 3; i++) {
        const angle = this.spin + (i * Math.PI * 2) / 3;
        ctx.beginPath();
        ctx.arc(node.x, node.y, r + 7, angle, angle + 1.25);
        ctx.stroke();
      }
    } else {
      // One tick per recent call. The newest is on the side facing the worker, and each call turns the wheel.
      const { recent, calls } = board?.providers[name as ProviderName] ?? { recent: [], calls: 0 };
      const facing = layout.vertical ? -Math.PI / 2 : Math.PI;
      ctx.lineWidth = 6;
      for (let age = 0; age < TICKS; age++) {
        const ok = recent[recent.length - 1 - age];
        const angle = facing + (this.wheel[name as ProviderName] - calls + age) * TICK;
        ctx.globalAlpha = alpha * (ok === undefined ? 1 : 1 - (age / TICKS) * 0.6);
        ctx.strokeStyle = ok === undefined ? colors.line : ok ? colors.ink : colors.bad;
        ctx.beginPath();
        ctx.arc(node.x, node.y, r + 9, angle - TICK * 0.34, angle + TICK * 0.34);
        ctx.stroke();
      }
    }
    ctx.globalAlpha = 1;
  }

  private drawHeat({ x, y }: Point, r: number, color: string, strength: number): void {
    if (strength <= 0) return;
    const { ctx } = this;
    const fill = ctx.createRadialGradient(x, y, 0, x, y, r * 2.4);
    fill.addColorStop(0, color);
    fill.addColorStop(0.4, `color-mix(in srgb, ${color} 28%, transparent)`);
    fill.addColorStop(1, 'transparent');
    ctx.globalAlpha = strength;
    ctx.fillStyle = fill;
    circle(ctx, { x, y }, r * 2.4);
    ctx.fill();
    ctx.globalAlpha = 1;
  }

  /** A tail as long as the message is fast. Batched by lane and fade, so hundreds cost a few strokes. */
  private drawTails(): void {
    const { ctx } = this;
    ctx.globalCompositeOperation = 'lighter';
    for (const lane of LANES) {
      const parts = TAIL_PARTS[lane];
      ctx.strokeStyle = this.colors.lanes[lane];
      for (let part = 0; part < parts; part++) {
        const fade = 1 - part / parts;
        ctx.globalAlpha = fade ** 2 * (lane === 'MARKETING' ? 0.5 : 0.85);
        ctx.lineWidth = SIZE[lane] * 1.5 * (0.35 + 0.65 * fade);
        ctx.beginPath();
        for (const sprite of this.sprites.values()) {
          if (sprite.lane !== lane || !sprite.route) continue;
          const piece = (sprite.speed * (lane === 'OTP' ? 0.13 : 0.07)) / parts;
          const a = pointAt(sprite.route, sprite.s - part * piece);
          const b = pointAt(sprite.route, sprite.s - (part + 1) * piece);
          ctx.moveTo(a.x, a.y);
          ctx.lineTo(b.x, b.y);
        }
        ctx.stroke();
      }
    }
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = 'source-over';
  }

  private drawHeads(): void {
    const { ctx, colors } = this;
    // OTP last, so nothing covers it.
    for (let i = LANES.length - 1; i >= 0; i--) {
      const lane = LANES[i]!;
      const size = SIZE[lane];
      for (const sprite of this.sprites.values()) {
        if (sprite.lane !== lane || sprite.x < -10) continue;
        const dead = sprite.station === 'dead' || sprite.station === 'expired';
        if (!dead && (lane === 'OTP' || (lane === 'TXN' && sprite.route))) {
          const halo = size * (sprite.route ? 9 : 6);
          ctx.globalCompositeOperation = 'lighter';
          ctx.drawImage(this.glow[lane], sprite.x - halo / 2, sprite.y - halo / 2, halo, halo);
          ctx.globalCompositeOperation = 'source-over';
        }
        ctx.fillStyle = dead ? colors.bad : colors.lanes[lane];
        circle(ctx, sprite, size);
        ctx.fill();
        if (sprite.route && !dead) {
          ctx.fillStyle = colors.ink;
          circle(ctx, sprite, size * 0.55);
          ctx.fill();
        }
        if (sprite.id === this.hovered) {
          ctx.strokeStyle = colors.ink;
          ctx.lineWidth = 1.5;
          circle(ctx, sprite, size + 5);
          ctx.stroke();
        }
      }
    }
  }
}

function cool(heat: number, dt: number): number {
  return heat < 0.01 ? 0 : heat * Math.exp(-dt * 3.2);
}

function pointAt({ points, at }: Route, s: number): Point {
  if (s <= 0) return points[0]!;
  let i = at.length - 1;
  while (i > 0 && at[i - 1]! > s) i--;
  const b = points[i]!;
  if (i === 0 || s >= at[i]!) return b;
  const a = points[i - 1]!;
  const t = (s - at[i - 1]!) / (at[i]! - at[i - 1]!);
  return { x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t };
}

function trace(ctx: CanvasRenderingContext2D, points: Point[]): void {
  ctx.beginPath();
  for (const point of points) ctx.lineTo(point.x, point.y);
  ctx.stroke();
}

function circle(ctx: CanvasRenderingContext2D, { x, y }: Point, r: number): void {
  ctx.beginPath();
  ctx.arc(x, y, r, 0, Math.PI * 2);
}

function glow(color: string): HTMLCanvasElement {
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = 64;
  const ctx = canvas.getContext('2d')!;
  const fill = ctx.createRadialGradient(32, 32, 0, 32, 32, 32);
  fill.addColorStop(0, `color-mix(in srgb, ${color} 65%, transparent)`);
  fill.addColorStop(0.35, `color-mix(in srgb, ${color} 20%, transparent)`);
  fill.addColorStop(1, 'transparent');
  ctx.fillStyle = fill;
  ctx.fillRect(0, 0, 64, 64);
  return canvas;
}
