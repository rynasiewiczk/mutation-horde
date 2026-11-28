package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

/**
 * The text the IDE's "Ignore..." action writes for a PIT workspace
 * (`adapters/ignore_marker_dialect_cases.json`, also run by the Kotlin side) is read back here: the
 * mutant it was written for is Ignored, and the marker raises no warning.
 */
class MarkerDialectRoundTripTest {
  @TempDir Path root;

  private static final String PKG = "org.pitest.mutationtest.engine.gregor.mutators.";

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> pitCases() throws Exception {
    Object all = MiniJson.parse(Files.readString(Path.of("../../ignore_marker_dialect_cases.json")));
    return ((List<Object>) all).stream().map(o -> (Map<String, Object>) o)
        .filter(c -> "pit".equals(c.get("dialect"))).collect(Collectors.toList());
  }

  private static String simpleClass(String mutatorId) {
    return MutatorSelection.classNames(List.of(mutatorId), "test", new ArrayList<>()).iterator().next();
  }

  private ControllerRun run(String language, String expected) throws Exception {
    boolean kotlin = language.equals("kotlin");
    Path dir = root.resolve(kotlin ? "src/main/kotlin/p" : "src/main/java/p");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve(kotlin ? "A.kt" : "A.java"), expected);
    Files.writeString(root.resolve("events"), "");
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    return new ControllerRun(props, List.of(root.resolve(kotlin ? "src/main/kotlin" : "src/main/java")),
        (ControllerRun.ClassBytes) name -> null, Map.of());
  }

  private static MutationDetails mutant(String file, int index, int line, String mutatorClass) {
    Location location = Location.location(ClassName.fromString("p.A"), "f", "()Z");
    return new MutationDetails(new MutationIdentifier(location, index, PKG + mutatorClass), file,
        "replaced", line, 0);
  }

  @Test
  void theMarkerThePitDialectWritesIsReadBackAndIgnoresItsMutant() throws Exception {
    List<Map<String, Object>> cases = pitCases();
    assertEquals(2, cases.size(), "the shared file holds a Java and a Kotlin PIT case");
    for (Map<String, Object> c : cases) {
      String expected = (String) c.get("expected");
      int markerLine = ((Number) c.get("line")).intValue();
      String file = c.get("language").equals("kotlin") ? "A.kt" : "A.java";
      String own = simpleClass((String) c.get("mutator"));
      String other = own.equals("MathMutator") ? "NegateConditionalsMutator" : "MathMutator";
      ControllerRun run = run((String) c.get("language"), expected);
      var kept = PlanInterceptorFactory.plan(run, List.of(mutant(file, 1, markerLine + 1, own),
          mutant(file, 2, markerLine + 1, other)), "controller");
      assertEquals(List.of(2), kept.stream().map(d -> d.getId().getFirstIndex()).collect(Collectors.toList()),
          c.get("name") + ": only the mutator the marker names is ignored");
      String tested = Files.readAllLines(root.resolve("events")).stream()
          .filter(e -> e.contains("\"type\":\"mutantTested\"")).collect(Collectors.joining("\n"));
      assertTrue(tested.contains("\"statusReason\":\"" + c.get("reason") + " (ignored by src/main/"
          + (file.endsWith(".kt") ? "kotlin" : "java") + "/p/" + file + ":" + markerLine + ")\""), tested);
      assertFalse(Files.readString(root.resolve("events")).contains("\"type\":\"warning\""),
          "a freshly written marker raises no warning");
    }
  }
}
