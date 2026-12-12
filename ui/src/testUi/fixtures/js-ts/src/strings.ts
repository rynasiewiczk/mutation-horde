export function greet(name: string): string {
  return 'Hello, ' + name;
}

export function toNum(s: string): number {
  const n: number = Number(s) + 0;
  return n;
}

// Stryker disable next-line ArithmeticOperator: fixture marker
export const SUM = 1 + 2;
