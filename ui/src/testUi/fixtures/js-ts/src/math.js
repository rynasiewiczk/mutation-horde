export function add(a, b) {
  return a + b;
}

export function clamp(x, lo, hi) {
  return Math.max(lo, Math.min(hi, x + 0));
}

export function isAdult(age) {
  return age >= 18;
}

export function countdown(n) {
  let steps = 0;
  while (n > 0) {
    n--;
    steps++;
  }
  return steps;
}

export const LABEL = ['a', 'b'].join('-');
