import { it, expect } from 'vitest';
import { add } from '../src/math.js';
it('add one', () => { expect(add(1, 1)).toBe(2); });
it('add two', () => { expect(add(2, 2)).toBe(4); });
it('add three', () => { expect(add(3, 3)).toBe(6); });
