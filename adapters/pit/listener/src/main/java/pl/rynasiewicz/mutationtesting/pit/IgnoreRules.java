package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * `mutation-ignore.json` in the workspace root, as the other adapters read it: `{"rules": [{"path"
 * | "call", "mutators"?, "reason"}]}`. A rule with a missing or blank reason is rejected with a
 * warning, the others still apply. A file that is not usable as a whole is {@link #malformed}: no
 * rule applies and the run is partial (fail closed). On PIT a rule's `mutators` name PIT mutator
 * ids or groups, as Mutator selection does.
 */
final class IgnoreRules {
  static final String FILE = "mutation-ignore.json";

  /** One usable rule; its [index] is its position in the file, valid or not. */
  static final class Rule implements Ignore {
    final int index;
    final String path;
    final String call;
    final String reason;
    private final Pattern pathPattern;
    private final Pattern callTarget;
    private final Pattern callMethod;
    private final Set<String> mutatorClasses;
    private final boolean mutatorsGiven;
    private final List<String> mutatorPatterns;

    Rule(int index, String path, String call, Set<String> mutatorClasses, boolean mutatorsGiven,
        String reason) {
      this(index, path, call, mutatorClasses, mutatorsGiven, reason, List.of());
    }

    Rule(int index, String path, String call, Set<String> mutatorClasses, boolean mutatorsGiven,
        String reason, List<String> mutatorPatterns) {
      this.mutatorPatterns = mutatorPatterns;
      this.index = index;
      this.path = path;
      this.call = call;
      this.reason = reason;
      this.pathPattern = path == null ? null : glob(path);
      // `<target glob>.<method>`; a bare `<method>` has no target and matches any owner.
      int dot = call == null ? -1 : call.lastIndexOf('.');
      this.callTarget = dot < 0 ? null : glob(call.substring(0, dot));
      this.callMethod = call == null ? null : glob(call.substring(dot + 1));
      this.mutatorClasses = mutatorClasses;
      this.mutatorsGiven = mutatorsGiven;
    }

    @Override
    public String source() {
      return FILE + "#" + index;
    }

    @Override
    public String auditId() {
      String id = FILE + ":" + (path != null ? "path=" + path : "call=" + call);
      return mutatorPatterns.isEmpty() ? id : id + " mutators=" + String.join(",", mutatorPatterns);
    }

    @Override
    public String statusReason() {
      return reason + " (ignored by " + source() + ")";
    }

    /** Whether the mutator filter accepts [mutator], a mutator's simple class name. */
    boolean mutatorOk(String mutator) {
      return !mutatorsGiven || mutatorClasses.contains(mutator.replaceAll("_\\d+$", ""));
    }

    boolean isCall() {
      return call != null;
    }

    /** Whether a `path` rule's glob covers [file], whatever the mutator. */
    boolean coversFile(String file) {
      return pathPattern != null && pathPattern.matcher(file).matches();
    }

    /** The simple class names of the mutators the rule's filter names; none without a filter. */
    boolean hasMutatorFilter() {
      return mutatorsGiven;
    }

    Set<String> namedMutators() {
      return mutatorsGiven ? mutatorClasses : Set.of();
    }

    boolean hasCallTarget() {
      return callTarget != null;
    }

    /** Whether [name], a call's method name, matches the rule's method part. */
    boolean callMethodMatches(String name) {
      // Kotlin compiles a call with default arguments to `<name>$default`.
      return callMethod != null && (callMethod.matcher(name).matches()
          || name.endsWith("$default") && callMethod.matcher(name.substring(0, name.length() - 8)).matches());
    }

    /**
     * Whether [owner], a dotted class name (`a.b.Outer$Inner`), matches the rule's target by its
     * qualified name, its simple name (`Outer$Inner`) or its innermost name (`Inner`).
     */
    boolean callTargetMatches(String owner) {
      if (callTarget == null) return true;
      // A Kotlin companion's calls have owner `Outer$Companion`; the rule names `Outer`.
      if (owner.endsWith("$Companion") && callTargetMatches(owner.substring(0, owner.length() - 10))) return true;
      String simple = owner.substring(owner.lastIndexOf('.') + 1);
      String innermost = simple.substring(simple.lastIndexOf('$') + 1);
      return callTarget.matcher(owner).matches() || callTarget.matcher(simple).matches()
          || callTarget.matcher(innermost).matches();
    }

    /** A `path` rule: the file glob and the mutator filter both match. */
    boolean matchesPath(String file, String mutator) {
      return pathPattern != null && pathPattern.matcher(file).matches() && mutatorOk(mutator);
    }
  }

  final List<Rule> rules;
  final List<String> warnings;
  final boolean malformed;

  private IgnoreRules(List<Rule> rules, List<String> warnings, boolean malformed) {
    this.rules = rules;
    this.warnings = warnings;
    this.malformed = malformed;
  }

  static IgnoreRules none() {
    return new IgnoreRules(List.of(), List.of(), false);
  }

  /** The file under [workspaceRoot]; a missing file is no rules, an unreadable one is malformed. */
  static IgnoreRules read(Path workspaceRoot) {
    Path file = workspaceRoot.resolve(FILE);
    if (!Files.exists(file)) return none();
    try {
      return parse(Files.readString(file, StandardCharsets.UTF_8));
    } catch (IOException | RuntimeException e) {
      return failClosed("cannot be read: " + e.getMessage());
    }
  }

  /** Never throws; null means the file does not exist. */
  static IgnoreRules parse(String text) {
    if (text == null) return none();
    Object json;
    try {
      json = MiniJson.parse(text);
    } catch (IllegalArgumentException e) {
      return failClosed("is not valid JSON: " + e.getMessage());
    }
    Object list = json instanceof Map ? ((Map<?, ?>) json).get("rules") : null;
    if (!(list instanceof List)) return failClosed("must be {\"rules\": [...]}");
    List<Rule> rules = new ArrayList<>();
    List<String> warnings = new ArrayList<>();
    List<?> entries = (List<?>) list;
    for (int i = 0; i < entries.size(); i++) {
      String source = FILE + "#" + i;
      String problem = null;
      Object entry = entries.get(i);
      if (!(entry instanceof Map)) {
        problem = "a rule must be an object";
      } else {
        Map<?, ?> m = (Map<?, ?>) entry;
        Object path = m.get("path");
        Object call = m.get("call");
        Object mutators = m.get("mutators") != null ? m.get("mutators") : List.of();
        Object reason = m.get("reason");
        if ((path == null) == (call == null)) {
          problem = "a rule needs exactly one of path and call";
        } else if (!((path != null ? path : call) instanceof String)) {
          problem = "path and call must be strings";
        } else if (!(mutators instanceof List)
            || ((List<?>) mutators).stream().anyMatch(x -> !(x instanceof String))) {
          problem = "mutators must be a list of strings";
        } else if (call instanceof String && (((String) call).trim().isEmpty()
            || ((String) call).trim().endsWith(".") || ((String) call).trim().startsWith("."))) {
          problem = "a call rule needs a method name, as <method> or <target>.<method>";
        } else if (!(reason instanceof String) || ((String) reason).trim().isEmpty()) {
          problem = "a rule needs a non-empty reason";
        } else {
          List<String> patterns = new ArrayList<>();
          for (Object x : (List<?>) mutators) patterns.add((String) x);
          boolean given = patterns.stream().anyMatch(p -> !p.trim().isEmpty());
          Set<String> classes = MutatorSelection.classNames(patterns, source + " mutators", warnings);
          rules.add(new Rule(i, (String) path, call == null ? null : ((String) call).trim(), classes, given, ((String) reason).trim(),
              patterns.stream().map(String::trim).filter(p -> !p.isEmpty()).sorted().collect(java.util.stream.Collectors.toList())));
        }
      }
      if (problem != null) warnings.add("pit: " + source + ": " + problem + "; the rule is ignored");
    }
    return new IgnoreRules(rules, warnings, false);
  }

  private static IgnoreRules failClosed(String why) {
    return new IgnoreRules(List.of(),
        List.of("pit: " + FILE + " " + why + "; no ignore rule was applied"), true);
  }

  /**
   * The first rule, in file order, covering the mutant, or null: a `path` rule by the file and the
   * mutator, a `call` rule by [callMatch] (which also applies the mutator filter).
   */
  Rule firstMatch(String file, String mutator, java.util.function.Predicate<Rule> callMatch) {
    for (Rule rule : rules) {
      if (rule.isCall() ? callMatch.test(rule) : rule.matchesPath(file, mutator)) return rule;
    }
    return null;
  }

  /** The first `path` rule covering the mutant, or null. */
  Rule firstPathMatch(String file, String mutator) {
    return firstMatch(file, mutator, r -> false);
  }

  /** Why a run with these rules is partial, or null: a file that cannot be used applies no rule. */
  String partialReason() {
    return malformed ? FILE + " is malformed; no ignore rule was applied" : null;
  }

  /** `**` spans folders, `*` stays within one, `?` is one character of a folder. */
  static Pattern glob(String glob) {
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < glob.length(); i++) {
      char c = glob.charAt(i);
      if (c == '*' && i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
        boolean slash = i + 2 < glob.length() && glob.charAt(i + 2) == '/';
        b.append(slash ? "(?:.*/)?" : ".*");
        i += slash ? 2 : 1;
      } else if (c == '*') {
        b.append("[^/]*");
      } else if (c == '?') {
        b.append("[^/]");
      } else {
        b.append(Pattern.quote(String.valueOf(c)));
      }
    }
    return Pattern.compile(b.toString());
  }
}
