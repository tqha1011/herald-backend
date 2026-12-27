import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Lane } from './board';
import { parseLoad, RUSH_HOUR, runLoad, type Load } from './load';

const LOAD: Load = { seconds: 2, perSecond: { OTP: 5, TXN: 20, MARKETING: 100 } };

describe('runLoad', () => {
  beforeEach(() => void vi.useFakeTimers());
  afterEach(() => void vi.useRealTimers());

  const count = (sent: Lane[], lane: Lane) => sent.filter((l) => l === lane).length;

  it('sends every lane at its own rate, spread over the time', async () => {
    const sent: Lane[] = [];
    const run = runLoad(() => LOAD, async (lane) => void sent.push(lane), new AbortController().signal);
    await vi.advanceTimersByTimeAsync(1000);
    expect(count(sent, 'MARKETING')).toBeGreaterThan(85);
    expect(count(sent, 'MARKETING')).toBeLessThan(115);
    await vi.advanceTimersByTimeAsync(1500);
    await expect(run).resolves.toEqual({ sent: 250, failed: 0 });
    expect([count(sent, 'OTP'), count(sent, 'TXN'), count(sent, 'MARKETING')]).toEqual([10, 40, 200]);
  });

  it('follows a change of rate and length while it runs', async () => {
    let load = LOAD;
    const sent: Lane[] = [];
    const run = runLoad(() => load, async (lane) => void sent.push(lane), new AbortController().signal);
    await vi.advanceTimersByTimeAsync(1000);
    const before = count(sent, 'TXN');
    load = { seconds: 3, perSecond: { OTP: 5, TXN: 20, MARKETING: 0 } };
    const marketing = count(sent, 'MARKETING');
    await vi.advanceTimersByTimeAsync(2500);
    await run;
    expect(count(sent, 'MARKETING')).toBe(marketing);
    expect(count(sent, 'TXN') - before).toBeGreaterThan(35);
    expect(count(sent, 'OTP')).toBe(15);
  });

  it('stops when told to', async () => {
    const stop = new AbortController();
    let sent = 0;
    const run = runLoad(() => LOAD, async () => void (sent += 1), stop.signal);
    await vi.advanceTimersByTimeAsync(500);
    stop.abort();
    const before = sent;
    await vi.advanceTimersByTimeAsync(3000);
    expect(sent).toBe(before);
    expect((await run).sent).toBe(before);
  });

  it('does not pile up requests when the API is slow', async () => {
    let open = 0;
    const stop = new AbortController();
    void runLoad(() => LOAD, () => new Promise(() => void (open += 1)), stop.signal);
    await vi.advanceTimersByTimeAsync(5000);
    expect(open).toBeLessThanOrEqual(64);
    stop.abort();
  });

  it('does not send a backlog in one go once a stuck API answers', async () => {
    const waiting: (() => void)[] = [];
    let stuck = true;
    let calls = 0;
    const stop = new AbortController();
    void runLoad(() => ({ ...LOAD, seconds: 60 }), () => {
      calls += 1;
      return stuck ? new Promise((resolve) => void waiting.push(resolve)) : Promise.resolve();
    }, stop.signal);
    await vi.advanceTimersByTimeAsync(20_000);
    stuck = false;
    waiting.forEach((resolve) => resolve());
    const before = calls;
    await vi.advanceTimersByTimeAsync(1000);
    expect(calls - before).toBeLessThan(125 * 3 + 10);
    stop.abort();
  });

  it('shares what the API can take between the lanes, by their rates', async () => {
    const sent: Lane[] = [];
    const stop = new AbortController();
    const storm: Load = { seconds: 60, perSecond: { OTP: 30, TXN: 100, MARKETING: 300 } };
    void runLoad(() => storm, (lane) => {
      sent.push(lane);
      return new Promise((resolve) => setTimeout(resolve, 500));
    }, stop.signal);
    await vi.advanceTimersByTimeAsync(20_000);
    stop.abort();
    expect(sent.length).toBeLessThan(3000);
    expect(count(sent, 'MARKETING') / sent.length).toBeGreaterThan(0.6);
    expect(count(sent, 'OTP') / sent.length).toBeGreaterThan(0.05);
  });

  it('counts failures and carries on', async () => {
    let calls = 0;
    const run = runLoad(() => LOAD, async () => {
      calls += 1;
      if (calls % 2 === 0) throw new Error('503');
    }, new AbortController().signal);
    await vi.advanceTimersByTimeAsync(2500);
    await expect(run).resolves.toEqual({ sent: 125, failed: 125 });
  });
});

describe('parseLoad', () => {
  it('reads back what was saved', () => {
    expect(parseLoad(JSON.stringify(LOAD))).toEqual(LOAD);
  });

  it.each([null, '', 'nonsense', '{}', '{"seconds":"x","perSecond":{"OTP":1,"TXN":1,"MARKETING":1}}'])(
    'falls back to the default for %s', (saved) => {
      expect(parseLoad(saved)).toEqual(RUSH_HOUR);
    });
});
