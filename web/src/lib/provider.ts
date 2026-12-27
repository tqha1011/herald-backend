import { BREAKER_PROBES, BREAKER_WAIT_MS, type Board, type ProviderName } from './board';

/** What the gateway does with a provider right now, in words. */
export type Tone = 'idle' | 'good' | 'busy' | 'bad';

export interface ProviderStatus {
  label: 'No calls yet' | 'Standby' | 'Healthy' | 'Taking over' | 'Failing' | 'Testing' | 'Cut off';
  detail: string;
  tone: Tone;
  /** Until the breaker lets a try through. Null when it is not cut off, or when that was never seen. */
  secondsLeft: number | null;
}

/** {@code broken} is what this page told the simulator, which the gateway only finds out by calling it. */
export function providerStatus(board: Board, name: ProviderName, broken: boolean, now: number): ProviderStatus {
  const { breaker, openedAt, probesOk, recent } = board.providers[name];
  const status = (label: ProviderStatus['label'], tone: Tone, detail: string, secondsLeft: number | null = null) =>
    ({ label, tone, detail, secondsLeft });

  if (breaker === 'open') {
    const fixed = broken ? '' : 'repaired, ';
    if (openedAt === null) return status('Cut off', 'bad', 'tried again every 30 s');
    const left = Math.max(0, Math.ceil((openedAt + BREAKER_WAIT_MS - now) / 1000));
    return left === 0
      ? status('Cut off', 'bad', 'will try the next message', 0)
      : status('Cut off', 'bad', `${fixed}next try in ${left} s`, left);
  }
  if (breaker === 'half-open') return status('Testing', 'busy', `${probesOk} of ${BREAKER_PROBES} tries ok`);

  const failures = recent.filter((ok) => !ok).length;
  const score = failures > 0 ? `${failures} of last ${recent.length} failed` : `last ${recent.length} calls ok`;
  const unnoticed = broken && failures === 0;

  if (name === 'secondary' && board.providers.primary.breaker === 'closed') {
    return status('Standby', 'idle', broken ? 'broken, but not called since' : 'used when primary is cut off');
  }
  if (recent.length === 0) return status('No calls yet', 'idle', unnoticed ? 'broken, but not called since' : 'send something');
  if (failures * 2 >= recent.length) return status('Failing', 'bad', score);
  return status(name === 'secondary' ? 'Taking over' : 'Healthy', 'good', unnoticed ? 'broken, but not called since' : score);
}
