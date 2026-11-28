package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.pitest.mutationtest.engine.gregor.MethodMutatorFactory;
import org.pitest.mutationtest.engine.gregor.config.Mutator;

/**
 * The protocol's `describe` command for PIT. Each preset runs it on PIT's tool classpath with the
 * build's own mutator setting, so the pitest version and the effective mutator set are the ones
 * the run will use:
 *
 * <pre>java -cp &lt;pitest + listener&gt; pl.rynasiewicz.mutationtesting.pit.Describe [--mutators a,b] [--input path]...</pre>
 */
public final class Describe {
  private Describe() {}

  public static void main(String[] argv) throws IOException {
    Args args = Args.parse(argv);
    Path self = selfJar();
    List<String> inputs = new ArrayList<>(args.inputs);
    if (self != null) inputs.add(self.toString());
    // Run from the workspace root, where the ignore file lives. A glob, unlike `inputs`, also sees
    // the file appear or disappear, so the controller re-describes then.
    System.out.println(document(adapterVersion(self), pitestVersion(), System.getProperty("java.version"),
        mutators(args.mutators), inputs, List.of(IgnoreRules.FILE),
        Map.of("ignoreFile", ignoreFingerprint(Paths.get("")))));
  }

  /** The effective mutator set for [configured] names or groups; none configured is PIT's defaults. */
  static List<String> mutators(List<String> configured) {
    List<String> names = configured.stream().map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toList());
    var factories = names.isEmpty() ? Mutator.newDefaults() : Mutator.fromStrings(names);
    return factories.stream().map(MethodMutatorFactory::getName).distinct().sorted().collect(Collectors.toList());
  }

  /** The `describe` document; the tool is left out when the pitest version is unknown. */
  static String document(String adapterVersion, String pitestVersion, String javaVersion, List<String> mutators,
      List<String> inputs) {
    return document(adapterVersion, pitestVersion, javaVersion, mutators, inputs, List.of(), Map.of());
  }

  /**
   * The same with [inputGlobs] and a [fingerprint] map, each left out when empty. The controller
   * records a fingerprint entry as `describe.<key>`, so a changed value reads as a changed config.
   */
  static String document(String adapterVersion, String pitestVersion, String javaVersion, List<String> mutators,
      List<String> inputs, List<String> inputGlobs, Map<String, String> fingerprint) {
    StringBuilder b = new StringBuilder("{\"adapter\":{\"id\":\"pit\",\"version\":").append(Json.str(adapterVersion)).append('}');
    if (pitestVersion != null) {
      b.append(",\"tool\":{\"name\":\"pitest\",\"version\":").append(Json.str(pitestVersion)).append('}');
    }
    b.append(",\"sdk\":{\"name\":\"java\",\"version\":").append(Json.str(javaVersion)).append('}');
    b.append(",\"mutators\":").append(Json.strs(mutators));
    b.append(",\"inputs\":").append(Json.strs(inputs));
    if (!inputGlobs.isEmpty()) b.append(",\"inputGlobs\":").append(Json.strs(inputGlobs));
    if (!fingerprint.isEmpty()) {
      b.append(",\"fingerprint\":{");
      boolean first = true;
      for (Map.Entry<String, String> e : new TreeMap<>(fingerprint).entrySet()) {
        if (!first) b.append(',');
        first = false;
        b.append(Json.str(e.getKey())).append(':').append(Json.str(e.getValue()));
      }
      b.append('}');
    }
    return b.append('}').toString();
  }

  /** The fingerprint of `mutation-ignore.json` under [workspaceRoot]: its SHA-256, or `none` when it does not exist. */
  static String ignoreFingerprint(Path workspaceRoot) throws IOException {
    Path file = workspaceRoot.resolve(IgnoreRules.FILE);
    return Files.isRegularFile(file) ? sha256(file) : "none";
  }

  private static String pitestVersion() {
    return Mutator.class.getPackage().getImplementationVersion();
  }

  /** The listener's declared version plus a hash of its jar, so a rebuilt listener reads as a new version. */
  private static String adapterVersion(Path self) throws IOException {
    String declared = Describe.class.getPackage().getImplementationVersion();
    String base = declared == null ? "dev" : declared;
    if (self == null || !Files.isRegularFile(self)) return base;
    return base + "+" + sha256(self).substring(0, 12);
  }

  private static Path selfJar() {
    try {
      return Paths.get(Describe.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    } catch (URISyntaxException | SecurityException | NullPointerException e) {
      return null;
    }
  }

  private static String sha256(Path file) throws IOException {
    try (InputStream in = Files.newInputStream(file)) {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] buffer = new byte[8192];
      for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
      StringBuilder hex = new StringBuilder();
      for (byte x : digest.digest()) hex.append(String.format("%02x", x));
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** `--mutators a,b` or `--mutators=a,b` (comma-separated, may be empty) and repeated `--input path`. */
  static final class Args {
    private static final String MUTATORS_JOINED = "--mutators=";

    final List<String> mutators;
    final List<String> inputs;

    private Args(List<String> mutators, List<String> inputs) {
      this.mutators = mutators;
      this.inputs = inputs;
    }

    static Args parse(String[] argv) {
      List<String> mutators = new ArrayList<>();
      List<String> inputs = new ArrayList<>();
      for (int i = 0; i < argv.length; i++) {
        if (argv[i].startsWith(MUTATORS_JOINED)) {
          mutators.addAll(Arrays.asList(argv[i].substring(MUTATORS_JOINED.length()).split(",")));
          continue;
        }
        String value = i + 1 < argv.length ? argv[i + 1] : "";
        switch (argv[i]) {
          case "--mutators": mutators.addAll(Arrays.asList(value.split(","))); i++; break;
          case "--input": inputs.add(value); i++; break;
          default: throw new IllegalArgumentException("unknown argument " + argv[i]);
        }
      }
      return new Args(mutators.stream().filter(s -> !s.isEmpty()).collect(Collectors.toList()), inputs);
    }
  }
}
