import 'rules/limits.dart';

int fee(int total) {
  return total >= threshold ? 0 : 49;
}
