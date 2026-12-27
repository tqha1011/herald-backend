import { describe, expect, it } from 'vitest';
import { advance, applyEvents, DWELL_MS, emptyBoard, percentile, type Board, type HeraldEvent, type Stage } from './board';

const T0 = Date.parse('2026-12-27T10:00:00Z');

function event(stage: Stage, over: Partial<HeraldEvent> = {}, atMs = 0): HeraldEvent {
  return {
    id: 'a', stream: 'OTP', stage, provider: null, attempt: stage === 'ACCEPTED' ? null : 1,
    detail: null, at: new Date(T0 + atMs).toISOString(), ...over,
  };
}

/** Lets every queued step play. */
function settle(board: Board): Board {
  let next = board;
  for (let now = 1; now <= 20; now++) next = advance(next, now * DWELL_MS * 2);
  return next;
}

const happy = [
  event('ACCEPTED'),
  event('SENDING'),
  event('PROVIDER_RESULT', { provider: 'primary', detail: 'OK' }),
  event('STATE_CHANGED', { provider: 'primary', detail: 'SENT' }, 420),
];

describe('board', () => {
  it('walks a message through every station, one step per dwell', () => {
    let board = applyEvents(emptyBoard(), happy, 0);
    const seen = [board.messages.get('a')!.shown];
    for (let i = 1; i <= 3; i++) {
      board = advance(board, i * DWELL_MS);
      seen.push(board.messages.get('a')!.shown);
    }
    expect(seen).toEqual(['queue', 'worker', 'primary', 'sent']);
  });

  it('does not move a message before the dwell has passed', () => {
    const board = applyEvents(emptyBoard(), happy, 0);
    expect(advance(board, DWELL_MS - 1)).toBe(board);
  });

  it('measures latency with the server timestamps, not the animation', () => {
    const board = applyEvents(emptyBoard(), happy, 0);
    expect(board.latencies.OTP).toEqual([420]);
    expect(board.sent.OTP).toBe(1);
  });

  it('still measures latency when ACCEPTED arrives after the send has finished', () => {
    const accepted = happy[0]!;
    const rest = happy.slice(1);
    const board = applyEvents(emptyBoard(), [...rest, accepted], 0);
    expect(board.latencies.OTP).toEqual([420]);
    expect(settle(board).messages.get('a')!.shown).toBe('sent');
  });

  it('sends a blocked message to the siding and lets the next attempt bring it back', () => {
    let board = applyEvents(emptyBoard(), [
      event('SENDING'),
      event('BLOCKED', { detail: 'rate limit exceeded' }),
    ], 0);
    expect(settle(board).messages.get('a')).toMatchObject({ shown: 'retry', reason: 'rate limit exceeded' });

    board = applyEvents(settle(board), [event('SENDING', { attempt: 2 })], 0);
    expect(board.messages.get('a')!.path).toContain('worker');
  });

  it('ignores a late event of an older attempt', () => {
    const board = applyEvents(emptyBoard(), [
      event('SENDING', { attempt: 2 }),
      event('STATE_CHANGED', { attempt: 1, detail: 'DEAD' }),
    ], 0);
    expect(settle(board).messages.get('a')!.shown).toBe('worker');
    expect(board.failed.OTP).toBe(0);
  });

  it('counts calls and failures per provider', () => {
    const board = applyEvents(emptyBoard(), [
      event('PROVIDER_RESULT', { provider: 'primary', detail: 'SIM_ERROR: simulated failure' }),
      event('PROVIDER_RESULT', { id: 'b', provider: 'secondary', detail: 'OK' }),
    ], 0);
    expect(board.providers.primary.recent).toEqual([false]);
    expect(board.providers.secondary.recent).toEqual([true]);
  });

  it('keeps one timing sample per send, stamped with when this page saw it', () => {
    const board = applyEvents(emptyBoard(), happy, 5000);
    expect(board.samples).toEqual([{ id: 'a', lane: 'OTP', ms: 420, seenAt: 5000 }]);
  });

  it('counts a state once even if it is delivered twice', () => {
    const board = applyEvents(emptyBoard(), [...happy, happy[3]!], 0);
    expect(board.sent.OTP).toBe(1);
    expect(board.latencies.OTP).toEqual([420]);
  });

  it('drops the oldest finished messages once there are too many', () => {
    const many = Array.from({ length: 900 }, (_, i) =>
      event('STATE_CHANGED', { id: `m${i}`, detail: 'SENT' }));
    const board = applyEvents(emptyBoard(), many, 0);
    expect(board.messages.size).toBeLessThanOrEqual(600);
    expect(board.messages.has('m899')).toBe(true);
    expect(board.sent.OTP).toBe(900);
  });

  it('never drops a waiting message to make room, however long the queue', () => {
    const waiting = Array.from({ length: 3000 }, (_, i) => event('ACCEPTED', { id: `w${i}` }));
    const done = Array.from({ length: 900 }, (_, i) => event('STATE_CHANGED', { id: `m${i}`, detail: 'SENT' }));
    const board = applyEvents(applyEvents(emptyBoard(), waiting, 0), done, 0);
    expect([...board.messages.values()].filter((m) => m.shown === 'queue' && !m.final)).toHaveLength(3000);
  });

  it('counts each accepted message once', () => {
    const board = applyEvents(emptyBoard(), [happy[0]!, happy[0]!, event('ACCEPTED', { id: 'b' })], 0);
    expect(board.accepted).toBe(2);
  });

  it('takes the nearest rank percentile', () => {
    expect(percentile([10, 40, 20, 30], 0.5)).toBe(20);
    expect(percentile([10, 40, 20, 30], 0.95)).toBe(40);
    expect(percentile([], 0.95)).toBeNull();
  });
});
