/// `>=`→`>` is an equivalent mutant: both branches return 0 at x == 0.
int abs(int x) {
  return x >= 0 ? x : -x;
}
