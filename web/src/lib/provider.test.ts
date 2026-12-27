import { describe, expect, it } from 'vitest';
import { applyEvents, BREAKER_WAIT_MS, clearBoard, emptyBoard, type Board, type HeraldEvent, type ProviderName } from './board';
import { providerStatus } from './provider';

let next = 0;
const result = (provider: ProviderName, detail = 'OK'): HeraldEvent => ({
  id: `m${next++}`, stream: 'TXN', stage: 'PROVIDER_RESULT', provider, attempt: 1, detail, at: '2026-12-27T10:00:00Z',
});
const FAIL = 'SIM_ERROR: simulated failure';
const times = (n: number, make: () => HeraldEvent) => Array.from({ length: n }, make);
const label = (board: Board, name: ProviderName, now = 0, broken = false) => providerStatus(board, name, broken, now).label;

/** Primary failed at 0 and the next message went to secondary. */
const cutOff = () => applyEvents(emptyBoard(), [...times(10, () => result('primary', FAIL)), result('secondary')], 0);

describe('provider status', () => {
  it('says nothing was seen before the first call', () => {
    expect(label(emptyBoard(), 'primary')).toBe('No calls yet');
    expect(label(emptyBoard(), 'secondary')).toBe('Standby');
  });

  it('is healthy while calls succeed, and failing before the breaker reacts', () => {
    let board = applyEvents(emptyBoard(), times(4, () => result('primary')), 0);
    expect(label(board, 'primary')).toBe('Healthy');
    board = applyEvents(board, times(4, () => result('primary', FAIL)), 0);
    expect(label(board, 'primary')).toBe('Failing');
  });

  it('is cut off once a message goes to secondary, and counts down to the next try', () => {
    const board = cutOff();
    expect(providerStatus(board, 'primary', true, 7000)).toMatchObject({ label: 'Cut off', secondsLeft: 23 });
    expect(label(board, 'secondary')).toBe('Taking over');
  });

  it('says a repaired provider is still cut off', () => {
    expect(providerStatus(cutOff(), 'primary', false, 7000).detail).toBe('repaired, next try in 23 s');
  });

  it('waits for a message when the countdown is over', () => {
    expect(providerStatus(cutOff(), 'primary', false, BREAKER_WAIT_MS + 1).detail).toBe('will try the next message');
  });

  it('is testing after the wait, then healthy after three good calls', () => {
    let board = applyEvents(cutOff(), [result('primary')], BREAKER_WAIT_MS + 500);
    expect(providerStatus(board, 'primary', false, BREAKER_WAIT_MS + 500)).toMatchObject({ label: 'Testing', detail: '1 of 3 tries ok' });
    board = applyEvents(board, times(2, () => result('primary')), BREAKER_WAIT_MS + 600);
    expect(label(board, 'primary', BREAKER_WAIT_MS + 600)).toBe('Healthy');
    expect(label(board, 'secondary', BREAKER_WAIT_MS + 600)).toBe('Standby');
  });

  it('starts the wait again when a try fails', () => {
    const at = BREAKER_WAIT_MS + 500;
    const board = applyEvents(cutOff(), [result('primary', FAIL)], at);
    expect(providerStatus(board, 'primary', true, at + 1000)).toMatchObject({ label: 'Cut off', secondsLeft: 29 });
  });

  it('does not take a late answer from before the cut for a try', () => {
    const board = applyEvents(cutOff(), [result('primary')], 400);
    expect(label(board, 'primary', 400)).toBe('Cut off');
  });

  it('does not cut primary off again for a secondary answer that arrives after recovery', () => {
    const at = BREAKER_WAIT_MS + 500;
    const board = applyEvents(cutOff(), [...times(3, () => result('primary')), result('secondary')], at);
    expect(label(board, 'primary', at)).toBe('Healthy');
  });

  it('shows both cut off when a message is held back for secondary', () => {
    const blocked: HeraldEvent = {
      ...result('primary'), stage: 'BLOCKED', provider: null, detail: 'circuit breaker open for secondary provider',
    };
    const board = applyEvents(cutOff(), [...times(10, () => result('secondary', FAIL)), blocked], 100);
    expect(label(board, 'primary', 100)).toBe('Cut off');
    expect(label(board, 'secondary', 100)).toBe('Cut off');
  });

  it('knows a provider is cut off even when the page was opened during the outage', () => {
    const board = applyEvents(emptyBoard(), [result('secondary')], 0);
    expect(providerStatus(board, 'primary', false, 0)).toMatchObject({ label: 'Cut off', secondsLeft: null });
  });

  it('does not count a rate limit as a failed provider', () => {
    const board = applyEvents(emptyBoard(), times(10, () => result('primary', 'HTTP_429: Too Many Requests')), 0);
    expect(label(board, 'primary')).not.toBe('Failing');
  });

  it('admits when a break has not been noticed yet', () => {
    const board = applyEvents(emptyBoard(), [result('primary')], 0);
    expect(providerStatus(board, 'primary', true, 0).detail).toBe('broken, but not called since');
  });

  it('still knows who is cut off after the board is cleared', () => {
    expect(label(clearBoard(cutOff()), 'primary')).toBe('Cut off');
  });
});
