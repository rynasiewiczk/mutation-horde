export function add(a, b) {
  return a + b;
}

export function clamp(value, min, max) {
  if (value < min) return min;
  if (value > max) return max;
  return value;
}

export function isAdult(age) {
  return age >= 18;
}

// Deliberately under-tested so some mutants survive.
export function label(n) {
  return n > 0 ? 'positive' : 'non-positive';
}

// A mutant flipping the loop condition never terminates: exercises Timeout.
export function sumTo(n) {
  let total = 0;
  for (let i = 1; i <= n; i++) {
    total += i;
  }
  return total;
}
