package pl.rynasiewicz.mutationtesting.pit;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The `KotlinDebug` stratum of a class's SMAP. Kotlin numbers code inlined from another file
 * (stdlib lambdas such as `any {}`) past the end of the source file; this stratum maps each such
 * range back to the call site: `23#1:33,3` means output lines 33..35 come from line 23.
 */
final class Smap {
  static final Smap EMPTY = new Smap(new ArrayList<>());

  private static final Pattern LINE =
      Pattern.compile("^(\\d+)(?:#\\d+)?(?:,\\d+)?:(\\d+)(?:,(\\d+))?$");

  private final List<int[]> ranges;

  private Smap(List<int[]> ranges) {
    this.ranges = ranges;
  }

  static Smap fromClass(byte[] bytes) {
    if (bytes == null) return EMPTY;
    String[] debug = new String[1];
    new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
      @Override
      public void visitSource(String source, String smap) {
        debug[0] = smap;
      }
    }, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES);
    return parse(debug[0]);
  }

  static Smap parse(String smap) {
    if (smap == null) return EMPTY;
    List<int[]> ranges = new ArrayList<>();
    boolean inStratum = false;
    boolean inLines = false;
    for (String raw : smap.split("\\R")) {
      String line = raw.trim();
      if (line.startsWith("*S ")) {
        inStratum = line.equals("*S KotlinDebug");
        inLines = false;
      } else if (line.startsWith("*L")) {
        inLines = inStratum;
      } else if (line.startsWith("*")) {
        inLines = false;
      } else if (inLines) {
        Matcher m = LINE.matcher(line);
        if (m.matches()) {
          int count = m.group(3) == null ? 1 : Integer.parseInt(m.group(3));
          ranges.add(new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), count});
        }
      }
    }
    return new Smap(ranges);
  }

  /** The call-site line for an output line, or the line itself when no range covers it. */
  int callSite(int line) {
    for (int[] r : ranges) {
      if (line >= r[1] && line < r[1] + r[2]) return r[0];
    }
    return line;
  }

  /** Whether a range maps [line] back to a call site. */
  boolean covers(int line) {
    for (int[] r : ranges) {
      if (line >= r[1] && line < r[1] + r[2]) return true;
    }
    return false;
  }
}
