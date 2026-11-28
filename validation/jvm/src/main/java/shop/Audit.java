package shop;

import java.util.ArrayList;
import java.util.List;

public final class Audit {
  private Audit() {}

  public static final List<String> ENTRIES = new ArrayList<>();

  public static void log(String message) {
    ENTRIES.add(message);
  }
}
