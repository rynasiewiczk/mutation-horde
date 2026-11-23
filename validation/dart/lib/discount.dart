/// Known survivor: the `>= 100` boundary is untested, so `>=`→`>` survives.
int rate(int total) {
  if (total >= 100) {
    return 10;
  }
  return 0;
}
