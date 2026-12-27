import { LANES, type Lane } from './board';

/** A steady stream of messages, given per lane, for some seconds. */
export interface Load {
  seconds: number;
  perSecond: Record<Lane, number>;
}

/** More marketing than its six workers can send, so its queue has to grow while OTPs keep coming. */
export const RUSH_HOUR: Load = { seconds: 30, perSecond: { OTP: 10, TXN: 40, MARKETING: 150 } };

export const PRESETS: { name: string; load: Load }[] = [
  { name: 'Quiet', load: { seconds: 30, perSecond: { OTP: 2, TXN: 10, MARKETING: 30 } } },
  { name: 'Busy', load: RUSH_HOUR },
  { name: 'Storm', load: { seconds: 60, perSecond: { OTP: 30, TXN: 100, MARKETING: 300 } } },
];

export const totalPerSecond = ({ perSecond }: Load) => perSecond.OTP + perSecond.TXN + perSecond.MARKETING;

export function parseLoad(saved: string | null): Load {
  try {
    const load = JSON.parse(saved!) as Load;
    const numbers = [load.seconds, ...LANES.map((lane) => load.perSecond[lane])];
    return numbers.every(Number.isFinite) ? load : RUSH_HOUR;
  } catch {
    return RUSH_HOUR;
  }
}

const TICK_MS = 50;
/** If the API cannot keep up, the page sends less instead of piling requests on it. */
const MAX_OPEN = 64;
/** What could not be sent for this long is dropped, so a stuck API is not hit with all of it at once. */
const MAX_BEHIND_SECONDS = 2;

/** Asks for the load on every tick, so it can be changed while it runs. */
export function runLoad(
  load: () => Load, send: (lane: Lane) => Promise<void>, signal: AbortSignal,
): Promise<{ sent: number; failed: number }> {
  return new Promise((resolve) => {
    const started = Date.now();
    const due: Record<Lane, number> = { OTP: 0, TXN: 0, MARKETING: 0 };
    let last = 0;
    let open = 0;
    let sent = 0;
    let failed = 0;
    let over = false;

    const finish = () => {
      over = true;
      clearInterval(timer);
      if (open === 0) resolve({ sent, failed });
    };

    const launch = (lane: Lane) => {
      open += 1;
      send(lane).then(() => void (sent += 1), () => void (failed += 1)).finally(() => {
        open -= 1;
        if (over && open === 0) resolve({ sent, failed });
      });
    };

    const timer = setInterval(() => {
      const { seconds, perSecond } = load();
      const elapsed = Math.min(seconds, (Date.now() - started) / 1000);
      const passed = Math.max(0, elapsed - last);
      last = elapsed;
      for (const lane of LANES) {
        due[lane] = Math.min(due[lane] + perSecond[lane] * passed, perSecond[lane] * MAX_BEHIND_SECONDS);
      }
      // The lane that is the furthest behind its rate goes next, so a full lane cannot starve the others.
      while (open < MAX_OPEN) {
        let next: Lane | null = null;
        for (const lane of LANES) {
          // The small addition makes up for rounding: ten times 0.1 is a little less than 1.
          if (due[lane] + 1e-6 < 1) continue;
          if (next === null || due[lane] / perSecond[lane] > due[next] / perSecond[next]) next = lane;
        }
        if (next === null) break;
        due[next] -= 1;
        launch(next);
      }
      if (elapsed >= seconds) finish();
    }, TICK_MS);

    signal.addEventListener('abort', finish, { once: true });
  });
}
