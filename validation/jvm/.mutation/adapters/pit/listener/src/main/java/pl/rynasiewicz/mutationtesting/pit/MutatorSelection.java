package pl.rynasiewicz.mutationtesting.pit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The workspace's mutator selection, from `MUTATION_MUTATORS`
 * (`{"include":[...],"exclude":[...]}`): case-insensitive globs over PIT mutator ids
 * (`MATH`, `REMOVE_CONDITIONALS_EQUAL_IF`) and group names (`DEFAULTS`, `STRONGER`, `ALL`,
 * `REMOVE_CONDITIONALS`, `RETURNS`). A mutant is used when it matches an include (or there is none)
 * and no exclude; exclude wins. Handed to PIT's own mutator list ({@link #mutators}), so an excluded
 * mutant is never generated. A pattern matching no known id or group is a warning, not a failure.
 * Parsed by hand: PIT's tool classpath has no JSON library a plugin may rely on.
 */
final class MutatorSelection {
  static final String ENV = "MUTATION_MUTATORS";

  /** Mutator id to the simple class name PIT reports for its mutants (the ids are the keys). */
  private static final Map<String, String> CLASS_NAMES = new LinkedHashMap<>();

  private static final Map<String, List<String>> GROUPS = new LinkedHashMap<>();

  static {
    String[][] ids = {
      {"CONDITIONALS_BOUNDARY", "ConditionalsBoundaryMutator"},
      {"CONSTRUCTOR_CALLS", "ConstructorCallMutator"},
      {"INCREMENTS", "IncrementsMutator"},
      {"INLINE_CONSTS", "InlineConstantMutator"},
      {"INVERT_NEGS", "InvertNegsMutator"},
      {"MATH", "MathMutator"},
      {"NEGATE_CONDITIONALS", "NegateConditionalsMutator"},
      {"NON_VOID_METHOD_CALLS", "NonVoidMethodCallMutator"},
      {"VOID_METHOD_CALLS", "VoidMethodCallMutator"},
      {"REMOVE_CONDITIONALS_ORDER_IF", "RemoveConditionalMutator_ORDER_IF"},
      {"REMOVE_CONDITIONALS_ORDER_ELSE", "RemoveConditionalMutator_ORDER_ELSE"},
      {"REMOVE_CONDITIONALS_EQUAL_IF", "RemoveConditionalMutator_EQUAL_IF"},
      {"REMOVE_CONDITIONALS_EQUAL_ELSE", "RemoveConditionalMutator_EQUAL_ELSE"},
      {"REMOVE_INCREMENTS", "RemoveIncrementsMutator"},
      {"TRUE_RETURNS", "BooleanTrueReturnValsMutator"},
      {"FALSE_RETURNS", "BooleanFalseReturnValsMutator"},
      {"EMPTY_RETURNS", "EmptyObjectReturnValsMutator"},
      {"NULL_RETURNS", "NullReturnValsMutator"},
      {"PRIMITIVE_RETURNS", "PrimitiveReturnsMutator"},
      {"EXPERIMENTAL_ARGUMENT_PROPAGATION", "ArgumentPropagationMutator"},
      {"EXPERIMENTAL_BIG_DECIMAL", "BigDecimalMutator"},
      {"EXPERIMENTAL_BIG_INTEGER", "BigIntegerMutator"},
      {"EXPERIMENTAL_MEMBER_VARIABLE", "MemberVariableMutator"},
      {"EXPERIMENTAL_NAKED_RECEIVER", "NakedReceiverMutator"},
      {"EXPERIMENTAL_SWITCH", "SwitchMutator"},
      {"REMOVE_SWITCH", "RemoveSwitchMutator"},
    };
    for (String[] id : ids) CLASS_NAMES.put(id[0], id[1]);
    List<String> returns =
        List.of("TRUE_RETURNS", "FALSE_RETURNS", "EMPTY_RETURNS", "NULL_RETURNS", "PRIMITIVE_RETURNS");
    List<String> defaults = new ArrayList<>(List.of("INVERT_NEGS", "MATH", "VOID_METHOD_CALLS",
        "REMOVE_CONDITIONALS_ORDER_ELSE", "REMOVE_CONDITIONALS_EQUAL_ELSE", "CONDITIONALS_BOUNDARY",
        "INCREMENTS"));
    defaults.addAll(returns);
    List<String> stronger = new ArrayList<>(defaults);
    stronger.addAll(List.of("EXPERIMENTAL_SWITCH", "REMOVE_CONDITIONALS_ORDER_IF",
        "REMOVE_CONDITIONALS_EQUAL_IF"));
    GROUPS.put("DEFAULTS", defaults);
    GROUPS.put("STRONGER", stronger);
    GROUPS.put("ALL", new ArrayList<>(CLASS_NAMES.keySet()));
    GROUPS.put("REMOVE_CONDITIONALS", List.of("REMOVE_CONDITIONALS_ORDER_IF",
        "REMOVE_CONDITIONALS_ORDER_ELSE", "REMOVE_CONDITIONALS_EQUAL_IF",
        "REMOVE_CONDITIONALS_EQUAL_ELSE"));
    GROUPS.put("RETURNS", returns);
  }

  private final Set<String> include;
  private final boolean includeGiven;
  private final Set<String> exclude;
  private final List<String> warnings;

  private MutatorSelection(Set<String> include, boolean includeGiven, Set<String> exclude,
      List<String> warnings) {
    this.include = include;
    this.includeGiven = includeGiven;
    this.exclude = exclude;
    this.warnings = warnings;
  }

  /** The selection in the variable, or null when it is unset or blank (nothing is filtered). */
  static MutatorSelection fromEnv(Map<String, String> env) {
    String json = env.get(ENV);
    if (json == null || json.isBlank()) return null;
    return parse(json);
  }

  /** Never throws: unreadable JSON selects everything and warns. */
  static MutatorSelection parse(String json) {
    List<String> warnings = new ArrayList<>();
    List<String> include = new ArrayList<>();
    List<String> exclude = new ArrayList<>();
    try {
      Reader r = new Reader(json);
      r.expect('{');
      if (r.peek() != '}') {
        do {
          String key = r.string();
          r.expect(':');
          List<String> list = r.strings();
          if (key.equals("include")) include = list;
          else if (key.equals("exclude")) exclude = list;
        } while (r.accept(','));
      }
      r.expect('}');
    } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
      warnings.add("pit: ignored an unreadable " + ENV + ": " + e.getMessage());
      return new MutatorSelection(Set.of(), false, Set.of(), warnings);
    }
    boolean includeGiven = include.stream().anyMatch(p -> !p.trim().isEmpty());
    Set<String> includeIds = resolve(include, "mutators.include", warnings);
    Set<String> excludeIds = resolve(exclude, "mutators.exclude", warnings);
    // An include naming nothing known selects nothing, as it does in the other adapters.
    if (includeGiven && includeIds.isEmpty()) {
      warnings.add("pit: no name in mutators.include is a known mutator; no mutants will run");
    }
    return new MutatorSelection(includeIds, includeGiven, excludeIds, warnings);
  }

  /** The ids the glob patterns select; each pattern may name a group or an id. */
  private static Set<String> resolve(List<String> patterns, String where, List<String> warnings) {
    Set<String> ids = new LinkedHashSet<>();
    for (String raw : patterns) {
      String pattern = raw.trim();
      if (pattern.isEmpty()) continue;
      Pattern glob = glob(pattern);
      boolean matched = false;
      for (Map.Entry<String, List<String>> group : GROUPS.entrySet()) {
        if (glob.matcher(group.getKey()).matches()) {
          ids.addAll(group.getValue());
          matched = true;
        }
      }
      for (String id : CLASS_NAMES.keySet()) {
        if (glob.matcher(id).matches()) {
          ids.add(id);
          matched = true;
        }
      }
      if (!matched) {
        warnings.add("pit: unknown mutator '" + pattern + "' in " + where + " (ids: "
            + String.join(", ", CLASS_NAMES.keySet()) + "; groups: "
            + String.join(", ", GROUPS.keySet()) + "); ignored");
      }
    }
    return ids;
  }

  /**
   * The simple class names PIT reports for the mutators [patterns] name (ids or groups, as in the
   * selection); an unknown pattern adds a warning naming [where] and selects nothing.
   */
  static Set<String> classNames(List<String> patterns, String where, List<String> warnings) {
    Set<String> names = new LinkedHashSet<>();
    for (String id : resolve(patterns, where, warnings)) names.add(CLASS_NAMES.get(id));
    return names;
  }

  /**
   * The simple class names of the mutators PIT's `mutators` list [names] leaves active: its
   * positive entries (`DEFAULTS` when there are none) minus its `-ID` entries, each an id or group.
   */
  static Set<String> activeClasses(Collection<String> names) {
    List<String> positive = new ArrayList<>();
    List<String> negative = new ArrayList<>();
    for (String raw : names) {
      String name = raw.trim();
      if (name.isEmpty()) continue;
      if (name.startsWith("-")) negative.add(name.substring(1));
      else positive.add(name);
    }
    if (positive.isEmpty()) positive.add("DEFAULTS");
    List<String> ignored = new ArrayList<>();
    Set<String> ids = resolve(positive, "mutators", ignored);
    ids.removeAll(resolve(negative, "mutators", ignored));
    Set<String> classes = new LinkedHashSet<>();
    for (String id : ids) classes.add(CLASS_NAMES.get(id));
    return classes;
  }

  /** The mutator ids whose simple class names are [classes]; a name that is no known mutator is skipped. */
  static List<String> idsForClasses(Collection<String> classes) {
    List<String> ids = new ArrayList<>();
    for (Map.Entry<String, String> e : CLASS_NAMES.entrySet()) {
      if (classes.contains(e.getValue())) ids.add(e.getKey());
    }
    return ids;
  }

  private static Pattern glob(String pattern) {
    StringBuilder b = new StringBuilder();
    for (char c : pattern.toCharArray()) {
      if (c == '*') b.append(".*");
      else if (c == '?') b.append('.');
      else b.append(Pattern.quote(String.valueOf(c)));
    }
    return Pattern.compile(b.toString(), Pattern.CASE_INSENSITIVE);
  }

  /** Warnings for unknown patterns, reported once per run. */
  List<String> warnings() {
    return warnings;
  }

  /**
   * The value of PIT's `mutators` parameter for this selection over the build's [configured] names
   * (`DEFAULTS` when empty). An include replaces them with its ids; each excluded id is added as
   * PIT's own `-ID` entry, which `Mutator.fromStrings` subtracts, so an excluded mutator is never
   * generated. An include that names nothing known yields every id and then removes them all.
   */
  List<String> mutators(Collection<String> configured) {
    List<String> out = new ArrayList<>();
    if (includeGiven && include.isEmpty()) {
      out.addAll(CLASS_NAMES.keySet());
      for (String id : CLASS_NAMES.keySet()) out.add("-" + id);
      return out;
    }
    if (includeGiven) out.addAll(include);
    else if (configured == null || configured.isEmpty()) out.add("DEFAULTS");
    else out.addAll(configured);
    for (String id : exclude) out.add("-" + id);
    return out;
  }

  private static final class Reader {
    private final String s;
    private int i;

    Reader(String s) {
      this.s = s;
    }

    char peek() {
      while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
      if (i >= s.length()) throw error("unexpected end");
      return s.charAt(i);
    }

    boolean accept(char ch) {
      if (peek() != ch) return false;
      i++;
      return true;
    }

    void expect(char ch) {
      if (!accept(ch)) throw error("expected '" + ch + "'");
    }

    List<String> strings() {
      List<String> out = new ArrayList<>();
      expect('[');
      if (peek() != ']') {
        do {
          out.add(string());
        } while (accept(','));
      }
      expect(']');
      return out;
    }

    String string() {
      expect('"');
      StringBuilder b = new StringBuilder();
      while (i < s.length() && s.charAt(i) != '"') {
        char ch = s.charAt(i++);
        if (ch == (char) 92) {
          char e = s.charAt(i++);
          if (e == 'u') {
            b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
            i += 4;
          } else {
            b.append(e);
          }
        } else {
          b.append(ch);
        }
      }
      if (i >= s.length()) throw error("unterminated string");
      i++;
      return b.toString();
    }

    private IllegalArgumentException error(String what) {
      return new IllegalArgumentException(what + " at " + i);
    }
  }
}
