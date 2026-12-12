import { describe, it, expect } from 'vitest';
import { greet, toNum, SUM } from '../src/strings';

describe('strings', () => {
  it('greets', () => { expect(greet('x')).toBe('Hello, x'); });
  it('toNum', () => { expect(toNum('4')).toBe(4); });
  it('sum', () => { expect(SUM).toBe(3); });
});
