import { describe, it, expect } from 'vitest';
import { add, clamp, isAdult, countdown, LABEL } from '../src/math.js';
import { ignoredByPath } from '../src/ignored.js';
import { spaced } from '../src/with space/spaced.js';

describe('math', () => {
  it('adds', () => { expect(add(2, 3)).toBe(5); });
  it('clamps', () => { expect(clamp(5, 0, 3)).toBe(3); });
  it('adult boundary is not asserted', () => { expect(isAdult(30)).toBe(true); });
  it('countdown', () => { expect(countdown(3)).toBe(3); });
  it('label', () => { expect(LABEL).toBe('a-b'); });
  it('ignored', () => { expect(ignoredByPath(3)).toBe(2); });
  it('spaced', () => { expect(spaced(1)).toBe(true); });
});
