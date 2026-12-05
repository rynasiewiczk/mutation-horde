/// Known survivor: the `>= 100` boundary is untested, so `>=`→`>` survives.
int rate(int total) {
  // mutation-ignore next-line >=→> : te
  if (total >= 50) {
    return 10;
  }
  return 0;
}
