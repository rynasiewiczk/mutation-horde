/// The `+`→`-` mutant of `i = i + 1` never terminates (Timeout).
int spin(int n) {
  var i = 0;
  var s = 0;
  while (i < n) {
    s = s + i;
    i = i + 1;
  }
  return s;
}
