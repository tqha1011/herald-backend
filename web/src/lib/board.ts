/**
 * Turns the event stream into what the board draws. Pure: every function returns a new board, or the same
 * one when nothing changed.
 *
 * <p>A send takes tens of milliseconds, too fast to see, so each message queues its stations and the
 * picture walks through them one dwell at a time. Latency and counts use the server's timestamps and
 * update at once.
 */
export type Lane = 'OTP' | 'TXN' | 'MARKETING';
export type Stage = 'ACCEPTED' | 'SENDING' | 'PROVIDER_RESULT' | 'BLOCKED' | 'STATE_CHANGED';
export type ProviderName = 'primary' | 'secondary';
export type Station = 'queue' | 'worker' | ProviderName | 'retry' | 'sent' | 'dead' | 'expired';

export interface HeraldEvent {
  id: string;
  stream: Lane;
  stage: Stage;
  provider: ProviderName | null;
  attempt: number | null;
  detail: string | null;
  at: string;
}

export interface Message {
  id: string;
  lane: Lane;
  /** Where the picture has it. */
  shown: Station;
  shownAt: number;
  /** Stations it still has to walk through. */
  path: Station[];
  attempt: number;
  provider: ProviderName | null;
  reason: string | null;
  acceptedAt: number | null;
  doneAt: number | null;
  final: 'sent' | 'dead' | 'expired' | null;
}

export interface Sample {
  id: string;
  lane: Lane;
  /** Accepted to sent, by the server's clock. */
  ms: number;
  /** By this browser's clock: the time axis of the chart. */
  seenAt: number;
}

export interface ProviderState {
  calls: number;
  recent: boolean[];
  /**
   * The gateway does not publish its breakers, but it calls secondary only when primary's breaker refuses,
   * so the calls show what the breaker did.
   */
  breaker: 'closed' | 'open' | 'half-open';
  /** By this browser's clock. Null when it opened before the page did. */
  openedAt: number | null;
  lastFailedAt: number | null;
  probesOk: number;
}

export interface Board {
  messages: Map<string, Message>;
  samples: Sample[];
  latencies: Record<Lane, number[]>;
  accepted: number;
  sent: Record<Lane, number>;
  failed: Record<Lane, number>;
  providers: Record<ProviderName, ProviderState>;
  log: HeraldEvent[];
}

export const LANES: Lane[] = ['OTP', 'TXN', 'MARKETING'];
export const DWELL_MS = 320;
/** The defaults of herald.circuit-breaker in application.yaml. */
export const BREAKER_WAIT_MS = 30_000;
export const BREAKER_PROBES = 3;
const MAX_FINISHED = 500;
const MAX_PATH = 6;
const MAX_LATENCIES = 300;
/** Room for a whole storm, so its OTPs are still there when the last marketing message is out. */
const MAX_SAMPLES = 40_000;
const RECENT_CALLS = 20;
const MAX_LOG = 60;

const UNSEEN: ProviderState = {
  calls: 0, recent: [], breaker: 'closed', openedAt: null, lastFailedAt: null, probesOk: 0,
};

export function emptyBoard(): Board {
  return {
    messages: new Map(),
    samples: [],
    latencies: { OTP: [], TXN: [], MARKETING: [] },
    accepted: 0,
    sent: { OTP: 0, TXN: 0, MARKETING: 0 },
    failed: { OTP: 0, TXN: 0, MARKETING: 0 },
    providers: { primary: UNSEEN, secondary: UNSEEN },
    log: [],
  };
}

/** Forgets the messages, not the providers: a cut-off provider stays cut off. */
export function clearBoard(board: Board): Board {
  return { ...emptyBoard(), providers: board.providers };
}

export function applyEvents(board: Board, events: HeraldEvent[], now: number): Board {
  if (events.length === 0) return board;
  const next: Board = {
    ...board,
    messages: new Map(board.messages),
    // Copied once per batch and pushed to: a copy per message would be slow under load.
    samples: [...board.samples],
    latencies: {
      OTP: [...board.latencies.OTP], TXN: [...board.latencies.TXN], MARKETING: [...board.latencies.MARKETING],
    },
    sent: { ...board.sent },
    failed: { ...board.failed },
    providers: { ...board.providers },
    log: [...events].reverse().concat(board.log).slice(0, MAX_LOG),
  };
  for (const event of events) apply(next, event, now);
  prune(next);
  next.samples = next.samples.slice(-MAX_SAMPLES);
  for (const lane of LANES) next.latencies[lane] = next.latencies[lane].slice(-MAX_LATENCIES);
  return next;
}

function apply(board: Board, event: HeraldEvent, now: number): void {
  const at = Date.parse(event.at);
  const known = board.messages.get(event.id);
  const message: Message = known
    ? { ...known, path: [...known.path] }
    : {
        id: event.id, lane: event.stream, shown: 'queue', shownAt: now, path: [], attempt: 0,
        provider: null, reason: null, acceptedAt: null, doneAt: null, final: null,
      };

  if (event.stage === 'ACCEPTED') {
    // It can arrive after the worker's events: the relay is quick.
    if (message.acceptedAt === null) {
      message.acceptedAt = at;
      board.accepted += 1;
      recordLatency(board, message, now);
    }
    board.messages.set(event.id, message);
    return;
  }

  const attempt = event.attempt ?? message.attempt;
  // A replay from the DLQ starts a new attempt, so a finished message only moves for a newer one.
  if (attempt < message.attempt || (message.final && attempt === message.attempt)) return;
  message.attempt = attempt;

  switch (event.stage) {
    case 'SENDING':
      message.final = null;
      step(message, 'worker');
      break;
    case 'PROVIDER_RESULT': {
      const name = event.provider;
      if (!name) break;
      message.provider = name;
      step(message, name);
      if (name === 'secondary') refused(board, 'primary', now);
      answered(board, name, event.detail, now);
      break;
    }
    case 'BLOCKED':
      message.reason = event.detail;
      if (event.detail?.startsWith('circuit breaker open for secondary')) {
        refused(board, 'primary', now);
        refused(board, 'secondary', now);
      }
      step(message, 'retry');
      break;
    case 'STATE_CHANGED':
      if (event.detail === 'RETRY_WAIT') {
        step(message, 'retry');
      } else if (event.detail === 'SENT') {
        message.final = 'sent';
        message.doneAt = at;
        step(message, 'sent');
        board.sent[message.lane] += 1;
        recordLatency(board, message, now);
      } else if (event.detail === 'DEAD' || event.detail === 'EXPIRED') {
        message.final = event.detail === 'DEAD' ? 'dead' : 'expired';
        step(message, message.final);
        board.failed[message.lane] += 1;
      }
      break;
  }
  board.messages.set(event.id, message);
}

/** The breaker of {@code name} let no call through. */
function refused(board: Board, name: ProviderName, now: number): void {
  const state = board.providers[name];
  if (state.breaker === 'half-open') return;
  if (state.breaker === 'open') {
    // Still refusing after the wait: it opened again without this page seeing the failed try.
    if (state.openedAt !== null && now > state.openedAt + BREAKER_WAIT_MS + 1000) {
      board.providers[name] = { ...state, openedAt: null };
    }
    return;
  }
  // Only failures open a breaker. Without one, this is news from before it closed.
  if (state.recent.length > 0 && !state.recent.includes(false)) return;
  board.providers[name] = { ...state, breaker: 'open', openedAt: state.lastFailedAt };
}

function answered(board: Board, name: ProviderName, detail: string | null, now: number): void {
  const state = board.providers[name];
  const ok = detail === 'OK';
  // A refused request says nothing about the provider's health, and the breaker ignores it too.
  const neutral = !ok && /^(HTTP_4|RATE_LIMITED|INVALID_RECIPIENT)/.test(detail ?? '');
  const next: ProviderState = { ...state, calls: state.calls + 1 };
  board.providers[name] = next;
  if (neutral) return;

  // Calls already running when it opened still answer; only one after the wait is a try.
  const waited = state.openedAt === null || now >= state.openedAt + BREAKER_WAIT_MS - 1000;
  const probe = state.breaker === 'half-open' || (state.breaker === 'open' && waited);
  const fresh = state.breaker === 'open' && waited;
  next.recent = [...(fresh ? [] : state.recent), ok].slice(-RECENT_CALLS);
  if (!ok) next.lastFailedAt = now;
  if (!probe) return;

  next.probesOk = ok ? (fresh ? 0 : state.probesOk) + 1 : 0;
  next.breaker = !ok ? 'open' : next.probesOk >= BREAKER_PROBES ? 'closed' : 'half-open';
  next.openedAt = ok ? null : now;
}

function step(message: Message, station: Station): void {
  if ((message.path.at(-1) ?? message.shown) === station) return;
  message.path.push(station);
  // A message far behind skips the oldest steps rather than falling further behind.
  if (message.path.length > MAX_PATH) message.path.shift();
}

/** Only once both ends are known; whichever arrives second records it. */
function recordLatency(board: Board, message: Message, now: number): void {
  if (message.final !== 'sent' || message.acceptedAt === null || message.doneAt === null) return;
  const { id, lane } = message;
  const ms = message.doneAt - message.acceptedAt;
  board.latencies[lane].push(ms);
  board.samples.push({ id, lane, ms, seenAt: now });
}

/** Waiting messages all stay, since they are what the queue counts show. A Map keeps the oldest first. */
function prune(board: Board): void {
  let extra = -MAX_FINISHED;
  for (const message of board.messages.values()) if (message.final) extra += 1;
  if (extra <= 0) return;
  for (const [id, message] of board.messages) {
    if (!message.final) continue;
    board.messages.delete(id);
    extra -= 1;
    if (extra === 0) return;
  }
}

export function advance(board: Board, now: number): Board {
  let messages: Map<string, Message> | null = null;
  for (const [id, message] of board.messages) {
    if (message.path.length === 0 || now - message.shownAt < DWELL_MS) continue;
    const [shown, ...path] = message.path;
    messages ??= new Map(board.messages);
    messages.set(id, { ...message, shown: shown!, shownAt: now, path });
  }
  return messages ? { ...board, messages } : board;
}

export function percentile(values: number[], p: number): number | null {
  if (values.length === 0) return null;
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.ceil(p * sorted.length) - 1]!;
}

/** How many messages the picture has at each place. */
export interface Tally {
  queue: Record<Lane, number>;
  worker: number;
  retry: number;
  /** Accepted and not finished, wherever they are. */
  unfinished: number;
}

export function tally(board: Board): Tally {
  const counts: Tally = { queue: { OTP: 0, TXN: 0, MARKETING: 0 }, worker: 0, retry: 0, unfinished: 0 };
  for (const message of board.messages.values()) {
    if (message.shown === 'queue') counts.queue[message.lane] += 1;
    else if (message.shown === 'worker') counts.worker += 1;
    else if (message.shown === 'retry') counts.retry += 1;
    if (!message.final) counts.unfinished += 1;
  }
  return counts;
}
