import { describe, expect, it } from 'vitest';
import { LANES } from './board';
import { capacity, queueSlot, route, stageLayout, type Point } from './layout';

const distance = (a: Point, b: Point) => Math.hypot(a.x - b.x, a.y - b.y);

it('follows the page, whose width counts the scrollbar that the stage does not have', () => {
  expect(stageLayout(805, 700, false).vertical).toBe(false);
});

describe.each([
  ['wide', 1440, 640],
  ['narrow', 390, 860],
])('%s stage', (_name, width, height) => {
  const layout = stageLayout(width, height);

  it('keeps every node and its ring on the stage', () => {
    for (const node of Object.values(layout.nodes)) {
      expect(node.x - node.r).toBeGreaterThanOrEqual(0);
      expect(node.x + node.r).toBeLessThanOrEqual(width);
      expect(node.y - node.r).toBeGreaterThanOrEqual(0);
      expect(node.y + node.r).toBeLessThanOrEqual(height);
    }
  });

  it('puts the head of a queue nearest the worker', () => {
    for (const lane of LANES) {
      expect(distance(queueSlot(layout, lane, 0, 0)!, layout.nodes.worker))
        .toBeLessThan(distance(queueSlot(layout, lane, 0, 1)!, layout.nodes.worker));
    }
  });

  it('gives waiting messages separate places until the lane is full', () => {
    for (const lane of LANES) {
      const full = capacity(layout, lane);
      const slots = Array.from({ length: layout.lanes[lane].rows }, (_, row) =>
        Array.from({ length: full }, (_, place) => queueSlot(layout, lane, row, place)!)).flat();
      for (let i = 0; i < slots.length; i++) {
        for (let j = i + 1; j < slots.length; j++) expect(distance(slots[i]!, slots[j]!)).toBeGreaterThan(5);
      }
      expect(queueSlot(layout, lane, 0, full)).toBeNull();
    }
  });

  it('routes from where the message is to the station it goes to', () => {
    const start = queueSlot(layout, 'OTP', 0, 3)!;
    const points = route(layout, 'OTP', 'queue', 'worker', start);
    expect(points[0]).toEqual(start);
    expect(distance(points.at(-1)!, layout.nodes.worker)).toBeLessThan(0.01);
  });

  it('takes accepted messages off the stage', () => {
    const end = route(layout, 'TXN', 'primary', 'sent', layout.nodes.primary).at(-1)!;
    expect(end.x > width || end.y > height).toBe(true);
  });
});
