import { test } from 'node:test';
import assert from 'node:assert/strict';
import { add, clamp, isAdult, label, sumTo } from '../src/calc.js';
import '../src/untested.js';

test('add', () => assert.equal(add(2, 3), 5));
test('clamp', () => {
  assert.equal(clamp(5, 0, 10), 5);
  assert.equal(clamp(-1, 0, 10), 0);
  assert.equal(clamp(11, 0, 10), 10);
});
test('isAdult', () => assert.equal(isAdult(30), true));
test('label', () => assert.equal(label(5), 'positive'));
test('sumTo', () => assert.equal(sumTo(4), 10));
