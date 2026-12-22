import { describe, expect, it } from 'vitest';
import { toXY } from './cars';
import { queueTrains } from './queue';

const run = (trains: { id: string; position: [number, number]; bearing: number }[]) => {
  queueTrains(trains, () => 100, 4, (t, metres) => {
    const h = (t.bearing * Math.PI) / 180;
    t.position = [t.position[0], t.position[1] - (Math.cos(h) * metres) / 110_540];
  });
  return trains.map((t) => toXY(...t.position)[1]);
};

describe('queueTrains', () => {
  it('stands three trains at one spot nose to tail', () => {
    const ys = run(['a', 'b', 'c'].map((id) => ({ id, position: [-73.99, 40.73], bearing: 0 }))).sort((a, b) => b - a);
    expect(ys[0] - ys[1]).toBeCloseTo(100, 0);
    expect(ys[1] - ys[2]).toBeCloseTo(100, 0);
  });

  it('leaves opposite directions where they are', () => {
    const ys = run([{ id: 'a', position: [-73.99, 40.73], bearing: 0 }, { id: 'b', position: [-73.99, 40.73], bearing: 180 }]);
    expect(ys[0]).toBe(ys[1]);
  });
});
