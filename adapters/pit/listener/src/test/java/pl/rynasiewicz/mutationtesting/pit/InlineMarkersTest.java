package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

class InlineMarkersTest {
  @TempDir Path root;

  private static final String PKG = "org.pitest.mutationtest.engine.gregor.mutators.";
  private static final String MATH = PKG + "MathMutator";
  private static final String BOUNDARY = PKG + "ConditionalsBoundaryMutator";
  private static final String JAVA = "src/main/java/p/J.java";

  private static MutationDetails mutant(String cls, String file, int index, int line, String mutator) {
    Location location = Location.location(ClassName.fromString(cls), "m", "()I");
    return new MutationDetails(new MutationIdentifier(location, index, mutator), file, "replaced", line, 0);
  }

  private static byte[] resource(String name) {
    try (InputStream in = InlineMarkersTest.class.getResourceAsStream("/kotlin-fixtures/" + name)) {
      return in == null ? null : in.readAllBytes();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private ControllerRun run(ControllerRun.ClassBytes bytes) throws Exception {
    Files.writeString(root.resolve("events"), "");
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    return new ControllerRun(props,
        List.of(root.resolve("src/main/java"), root.resolve("src/main/kotlin")), bytes, Map.of());
  }

  private ControllerRun java(String... lines) throws Exception {
    Path file = root.resolve(JAVA);
    Files.createDirectories(file.getParent());
    Files.writeString(file, String.join("\n", lines) + "\n");
    return run(name -> null);
  }

  /** The fixture's Kotlin sources under [dir], the compiled classes from the real Kotlin compiler. */
  private ControllerRun kotlin(String dir) throws Exception {
    Path target = root.resolve("src/main/kotlin/" + dir);
    Files.createDirectories(target);
    for (String name : List.of("Sample.kt", "Facade.kt")) {
      Files.write(target.resolve(name), resource("src/fx/" + name));
    }
    return run(name -> resource("classes/" + name.replace('.', '/') + ".class"));
  }

  private int lineOf(String relative, String snippet) throws Exception {
    List<String> lines = Files.readAllLines(root.resolve(relative));
    for (int i = 0; i < lines.size(); i++) if (lines.get(i).contains(snippet)) return i + 1;
    throw new IllegalArgumentException(snippet);
  }

  private static int maxLine(String cls, String method) {
    int[] max = {0};
    new ClassReader(resource("classes/" + cls.replace('.', '/') + ".class")).accept(new ClassVisitor(Opcodes.ASM9) {
      @Override
      public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
        if (!name.equals(method)) return null;
        return new MethodVisitor(Opcodes.ASM9) {
          @Override
          public void visitLineNumber(int line, org.objectweb.asm.Label start) {
            max[0] = Math.max(max[0], line);
          }
        };
      }
    }, 0);
    return max[0];
  }

  private List<String> events(String type) throws Exception {
    return Files.readAllLines(root.resolve("events")).stream()
        .filter(e -> e.contains("\"type\":\"" + type + "\"")).collect(Collectors.toList());
  }

  private static List<String> names(Collection<MutationDetails> ds) {
    return ds.stream().map(d -> d.getClassName().asJavaName() + "@" + d.getId().getFirstIndex())
        .collect(Collectors.toList());
  }

  private List<String> plan(ControllerRun run, MutationDetails... mutants) {
    return names(PlanInterceptorFactory.plan(run, List.of(mutants), "controller"));
  }

  @Test
  void aMarkerAboveAJavaLineIgnoresMutantsOnThatLineOnly() throws Exception {
    ControllerRun run = java("package p;", "class J {", "  int f(int a) {",
        "    // mutation-ignore next-line : reason one", "", "    // another comment",
        "    return a + 1;", "  }", "  int g(int a) {", "    return a + 2;", "  }", "}");
    assertEquals(List.of("p.J@2"), plan(run, mutant("p.J", "J.java", 1, 7, MATH), mutant("p.J", "J.java", 2, 10, MATH)));
    List<String> tested = events("mutantTested");
    assertEquals(1, tested.size(), tested.toString());
    assertTrue(tested.get(0).contains("\"file\":\"" + JAVA + "\""), tested.get(0));
    assertTrue(tested.get(0).contains("\"statusReason\":\"reason one (ignored by " + JAVA + ":4)\""), tested.get(0));
    assertTrue(tested.get(0).contains("\"status\":\"Ignored\""), tested.get(0));
  }

  @Test
  void blankLinesAndCommentsBetweenMarkerAndCodeAreSkipped() throws Exception {
    ControllerRun run = java("package p;", "class J {", "  // mutation-ignore next-line : r", "",
        "  /* a block", "     comment */", "  // line comment", "  int f = 1 + 2;", "  int g = 3 + 4;", "}");
    assertEquals(List.of("p.J@2"), plan(run, mutant("p.J", "J.java", 1, 8, MATH), mutant("p.J", "J.java", 2, 9, MATH)));
  }

  @Test
  void aMutatorFilterNamesPitIdsAndGroupsAndSelectsByMutator() throws Exception {
    ControllerRun run = java("package p;", "class J {", "  // mutation-ignore next-line MATH, REMOVE_CONDITIONALS : r",
        "  int f(int a) { return a + 1; }", "}");
    MutationDetails math = mutant("p.J", "J.java", 1, 4, MATH);
    MutationDetails removal = mutant("p.J", "J.java", 2, 4, PKG + "RemoveConditionalMutator_ORDER_IF");
    MutationDetails boundary = mutant("p.J", "J.java", 3, 4, BOUNDARY);
    assertEquals(List.of("p.J@3"), plan(run, math, removal, boundary));
  }

  @Test
  void aMarkerWithoutAFilterIgnoresEveryMutatorAndStackedMarkersShareTheLine() throws Exception {
    ControllerRun run = java("package p;", "class J {", "  // mutation-ignore next-line MATH : one",
        "  // mutation-ignore next-line CONDITIONALS_BOUNDARY : two", "  int f(int a) { return a + 1; }", "}");
    assertEquals(List.of("p.J@3"), plan(run, mutant("p.J", "J.java", 1, 5, MATH), mutant("p.J", "J.java", 2, 5, BOUNDARY),
        mutant("p.J", "J.java", 3, 5, PKG + "IncrementsMutator")));
  }

  @Test
  void aMarkerAboveTheFirstLineOfAMultiLineStatementMatchesThatLineOnly() throws Exception {
    ControllerRun run = java("package p;", "class J {", "  int f(int a, int b) {",
        "    // mutation-ignore next-line : first line only", "    int x = a +", "        b;", "    return x;", "  }", "}");
    assertEquals(List.of("p.J@2"), plan(run, mutant("p.J", "J.java", 1, 5, MATH), mutant("p.J", "J.java", 2, 6, MATH)));
  }

  @Test
  void aMarkerInsideAJavaTextBlockOrStringLiteralIsNotAMarker() throws Exception {
    ControllerRun run = java("package p;", "class J {", "  String f(int a) {", "    String s = \"// mutation-ignore next-line : in a string\";",
        "    String t = \"\"\"", "        // mutation-ignore next-line : in a text block", "        \"\"\";", "    return s + t + (a + 1);", "  }", "}");
    assertEquals(List.of("p.J@1"), plan(run, mutant("p.J", "J.java", 1, 8, MATH)));
    assertTrue(events("warning").isEmpty(), events("warning").toString());
  }

  @Test
  void aMarkerInsideAKotlinRawStringIsNotAMarker() throws Exception {
    ControllerRun run = kotlin("fx");
    int ret = lineOf("src/main/kotlin/fx/Sample.kt", "return s + (n + 1)");
    assertEquals(List.of("fx.Raw@1"), plan(run, mutant("fx.Raw", "Sample.kt", 1, ret, MATH)));
  }

  @Test
  void anInlinedKotlinLineMatchesAtTheCallSiteNotAtTheInlineFunctionsDefinition() throws Exception {
    ControllerRun run = kotlin("fx");
    int inlinedLine = maxLine("fx.Caller", "inlined");
    int sourceLines = Files.readAllLines(root.resolve("src/main/kotlin/fx/Sample.kt")).size();
    assertTrue(inlinedLine > sourceLines, "the inlined body is numbered past the end of the file");
    int definition = lineOf("src/main/kotlin/fx/Sample.kt", "return block() + block()");
    assertEquals(List.of("fx.SampleKt@2"),
        plan(run, mutant("fx.Caller", "Sample.kt", 1, inlinedLine, MATH), mutant("fx.SampleKt", "Sample.kt", 2, definition, MATH)));
    String reason = events("mutantTested").get(0);
    assertTrue(reason.contains("inline call site (ignored by src/main/kotlin/fx/Sample.kt:9)"), reason);
  }

  @Test
  void aKotlinFacadeClassResolvesItsSourceByTheFileName() throws Exception {
    ControllerRun run = kotlin("fx");
    int line = lineOf("src/main/kotlin/fx/Facade.kt", "return a * 2");
    assertEquals(List.of("fx.Util@2"),
        plan(run, mutant("fx.Util", "Facade.kt", 1, line, MATH), mutant("fx.Util", "Facade.kt", 2, line, BOUNDARY)));
    assertTrue(events("mutantTested").get(0).contains("facade (ignored by src/main/kotlin/fx/Facade.kt:6)"), events("mutantTested").toString());
  }

  @Test
  void anUnresolvableSourceWarnsOncePerClassNamingItAndDoesNotCrash() throws Exception {
    ControllerRun run = kotlin("other");
    assertEquals(List.of("fx.Raw@1", "fx.Raw@2", "fx.Caller@3"),
        plan(run, mutant("fx.Raw", "Sample.kt", 1, 20, MATH), mutant("fx.Raw", "Sample.kt", 2, 21, MATH),
            mutant("fx.Caller", "Sample.kt", 3, 9, MATH)));
    List<String> warnings = events("warning");
    assertEquals(2, warnings.size(), warnings.toString());
    assertTrue(warnings.get(0).contains("fx.Raw") && warnings.get(0).contains("fx/Sample.kt"), warnings.get(0));
    assertTrue(warnings.get(1).contains("fx.Caller"), warnings.get(1));
  }

  @Test
  void aMarkerWithoutAReasonWarnsWithItsLocationAndIgnoresNothing() throws Exception {
    ControllerRun run = java("package p;", "class J {", "  // mutation-ignore next-line", "  int f(int a) { return a + 1; }", "}");
    assertEquals(List.of("p.J@1"), plan(run, mutant("p.J", "J.java", 1, 4, MATH)));
    List<String> warnings = events("warning");
    assertEquals(1, warnings.size(), warnings.toString());
    assertTrue(warnings.get(0).contains(JAVA + ":3"), warnings.get(0));
  }

  @Test
  void anUnknownMutatorInAMarkerWarnsAndTheMarkerMatchesNothing() throws Exception {
    ControllerRun run = java("package p;", "class J {", "  // mutation-ignore next-line NO_SUCH : r", "  int f(int a) { return a + 1; }", "}");
    assertEquals(List.of("p.J@1"), plan(run, mutant("p.J", "J.java", 1, 4, MATH)));
    assertTrue(events("warning").get(0).contains("unknown mutator 'NO_SUCH'"), events("warning").toString());
  }

  @Test
  void aMarkerWithNoCodeAfterItIgnoresNothing() throws Exception {
    ControllerRun run = java("package p;", "class J {", "  int f(int a) { return a + 1; }", "  // mutation-ignore next-line : r", "}");
    assertEquals(List.of("p.J@1"), plan(run, mutant("p.J", "J.java", 1, 3, MATH)));
  }

  @Test
  void anIgnoredMutantIsInTheFinalReportAtTheMarkedLine() throws Exception {
    ControllerRun run = java("package p;", "class J {", "  // mutation-ignore next-line : r", "  int f(int a) { return a + 1; }", "}");
    plan(run, mutant("p.J", "J.java", 1, 4, MATH));
    ControllerEventsListenerFactory.endRun(run, new java.util.LinkedHashMap<>(), List.of());
    String report = new String(Files.readAllBytes(root.resolve("report.json")), StandardCharsets.UTF_8);
    assertTrue(report.contains("\"status\":\"Ignored\",\"statusReason\":\"r (ignored by " + JAVA + ":3)\""), report);
  }
}
