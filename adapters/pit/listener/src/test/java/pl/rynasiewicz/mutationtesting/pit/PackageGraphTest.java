package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PackageGraphTest {
  @TempDir Path root;

  private final List<String> notes = new ArrayList<>();
  private final Map<String, String> sources = new LinkedHashMap<>();

  private PackageGraphTest put(String path, String text) {
    sources.put(path, text);
    return this;
  }

  /**
   * What each file reaches (its closure without itself). Every call also checks that the ring-shaped output reaches
   * exactly what the dense package-level graph reaches, so each fixture in this class is a case of that property.
   */
  private Map<String, List<String>> graph() {
    Map<String, List<String>> reached = reach(edges());
    assertEquals(reach(dense(PackageGraph.resolve(sources, note -> {}))), reached);
    return reached;
  }

  private Map<String, List<String>> edges() {
    return PackageGraph.build(sources, notes::add);
  }

  /** The dense package-level graph: each file to every file of its package and of each package it depends on. */
  private static Map<String, List<String>> dense(PackageGraph.Resolved r) {
    Map<String, List<String>> graph = new TreeMap<>();
    for (String path : r.all) {
      Set<String> to = new TreeSet<>();
      if (r.unparseable.contains(path)) {
        to.addAll(r.all);
      } else {
        for (Map.Entry<String, List<String>> pkg : r.filesOf.entrySet()) {
          if (pkg.getValue().contains(path) || r.packagesOf.get(path).contains(pkg.getKey())) to.addAll(pkg.getValue());
        }
        if (!r.unparseable.isEmpty()) to.addAll(r.unparseable);
      }
      to.remove(path);
      graph.put(path, new ArrayList<>(to));
    }
    return graph;
  }

  private static Map<String, List<String>> reach(Map<String, List<String>> graph) {
    Map<String, List<String>> reached = new TreeMap<>();
    for (String start : graph.keySet()) {
      Set<String> seen = new TreeSet<>();
      ArrayDeque<String> queue = new ArrayDeque<>(List.of(start));
      while (!queue.isEmpty()) {
        for (String next : graph.get(queue.poll())) if (seen.add(next)) queue.add(next);
      }
      seen.remove(start);
      reached.put(start, new ArrayList<>(seen));
    }
    return reached;
  }

  private static List<String> list(String... items) {
    return Arrays.asList(items);
  }

  private static String java(String pkg, String body) {
    return (pkg.isEmpty() ? "" : "package " + pkg + ";\n") + body;
  }

  @Test
  void aSameFileInItsPackageDependsOnItsPackageMatesWithoutAnImport() {
    put("a/A.java", java("p", "class A {}")).put("a/B.java", java("p", "class B {}")).put("c/C.java", java("q", "class C {}"));
    Map<String, List<String>> g = graph();
    assertEquals(list("a/B.java"), g.get("a/A.java"));
    assertEquals(list("a/A.java"), g.get("a/B.java"));
    assertEquals(list(), g.get("c/C.java"));
  }

  @Test
  void anExplicitImportReachesEveryFileOfThatPackage() {
    put("a/A.java", java("p", "import q.C;\nclass A {}"))
        .put("c/C.java", java("q", "class C {}"))
        .put("c/D.java", java("q", "class D {}"));
    assertEquals(list("c/C.java", "c/D.java"), graph().get("a/A.java"));
  }

  @Test
  void aWildcardImportNamesTheWholePackage() {
    put("a/A.java", java("p", "import q.*;\nclass A {}")).put("c/C.java", java("q", "class C {}")).put("c/D.java", java("q", "class D {}"));
    assertEquals(list("c/C.java", "c/D.java"), graph().get("a/A.java"));
  }

  @Test
  void aStaticImportNamesTheOwningClassesPackage() {
    put("a/A.java", java("p", "import static q.C.LIMIT;\nimport static q.C.*;\nclass A {}")).put("c/C.java", java("q", "class C {}"));
    assertEquals(list("c/C.java"), graph().get("a/A.java"));
  }

  @Test
  void aFullyQualifiedReferenceWithoutAnImportIsAnEdge() {
    put("a/A.java", java("p", "class A { int x = q.C.LIMIT; Object o = new q.sub.E(); }"))
        .put("c/C.java", java("q", "class C {}"))
        .put("e/E.java", java("q.sub", "class E {}"));
    assertEquals(list("c/C.java", "e/E.java"), graph().get("a/A.java"));
  }

  @Test
  void aFullyQualifiedReferenceInAStringCountsToo() {
    put("a/A.java", java("p", "class A { Object o = Class.forName(\"q.C\"); }")).put("c/C.java", java("q", "class C {}"));
    assertEquals(list("c/C.java"), graph().get("a/A.java"));
  }

  @Test
  void aReferenceInACommentIsNotAnEdge() {
    put("a/A.java", java("p", "// see q.C\n/* and q.C */\nclass A {}")).put("c/C.java", java("q", "class C {}"));
    assertEquals(list(), graph().get("a/A.java"));
  }

  @Test
  void anImportOfAJdkOrLibraryPackageIsNoEdge() {
    put("a/A.java", java("p", "import java.util.List;\nimport org.junit.jupiter.api.Test;\nclass A {}")).put("c/C.java", java("q", "class C {}"));
    assertEquals(list(), graph().get("a/A.java"));
  }

  @Test
  void aNestedPackageMatchesTheLongestKnownPrefix() {
    put("a/A.java", java("p", "import a.b.c.X;\nclass A {}"))
        .put("b/B.java", java("a.b", "class B {}"))
        .put("c/X.java", java("a.b.c", "class X {}"));
    assertEquals(list("c/X.java"), graph().get("a/A.java"));
    put("a/A.java", java("p", "import a.b.Y;\nclass A {}"));
    assertEquals(list("b/B.java"), graph().get("a/A.java"));
  }

  @Test
  void aPackageNeverMatchesOnAPartialSegment() {
    put("a/A.java", java("p", "import a.bc.Y;\nclass A { Object o = a.bcd.Z.make(); }")).put("b/B.java", java("a.b", "class B {}"));
    assertEquals(list(), graph().get("a/A.java"));
  }

  @Test
  void thePackageComesFromTheDeclarationNotTheFolder() {
    put("src/main/java/wrong/folder/A.java", java("p", "class A {}")).put("src/other/B.java", java("p", "class B {}"));
    assertEquals(list("src/other/B.java"), graph().get("src/main/java/wrong/folder/A.java"));
  }

  @Test
  void aJavaAndAKotlinFileOfOnePackageInDifferentSourceRootsDependOnEachOther() {
    put("src/main/java/p/A.java", java("p", "class A {}")).put("src/main/kotlin/p/K.kt", "package p\n\nclass K");
    Map<String, List<String>> g = graph();
    assertEquals(list("src/main/kotlin/p/K.kt"), g.get("src/main/java/p/A.java"));
    assertEquals(list("src/main/java/p/A.java"), g.get("src/main/kotlin/p/K.kt"));
  }

  @Test
  void theDefaultPackageFilesDependOnEachOther() {
    put("A.java", "class A {}").put("B.java", "class B {}").put("c/C.java", java("q", "class C {}"));
    Map<String, List<String>> g = graph();
    assertEquals(list("B.java"), g.get("A.java"));
    assertEquals(list("A.java"), g.get("B.java"));
    assertEquals(list(), g.get("c/C.java"));
  }

  @Test
  void fileAnnotationsBeforeThePackageAreSkipped() {
    put("a/K.kt", "@file:Suppress(\"unused\")\n@file:JvmName(\"Ks\")\npackage p\n\nimport q.C\n")
        .put("a/L.kt", "package p\n")
        .put("c/C.kt", "package q\n");
    assertEquals(list("a/L.kt", "c/C.kt"), graph().get("a/K.kt"));
  }

  @Test
  void thePackageLineIsLeftOutOfTheQualifiedNameScan() {
    put("a/A.java", java("q.deep", "class A {}")).put("c/C.java", java("q", "class C {}")).put("d/D.java", java("q.deep", "class D {}"));
    // A's own `package q.deep;` names package q, but that is no reference to q.
    assertEquals(list("d/D.java"), graph().get("a/A.java"));
  }

  @Test
  void aKotlinFileWhoseClassesDifferFromItsNameStillResolvesByPackage() {
    put("a/Util.kt", "package p\n\nclass Helper\nclass Other\n")
        .put("a/User.kt", "package r\n\nimport p.Helper\n\nclass User\n");
    assertEquals(list("a/Util.kt"), graph().get("a/User.kt"));
  }

  @Test
  void aKotlinImportAliasStillNamesItsPackage() {
    put("a/A.kt", "package r\n\nimport q.C as Other\nimport q.D as `Back Ticked`\n").put("c/C.kt", "package q\n");
    assertEquals(list("c/C.kt"), graph().get("a/A.kt"));
  }

  @Test
  void aKotlinBacktickedPackageSegmentIsRead() {
    put("a/A.kt", "package r\n\nimport `q`.C\n").put("c/C.kt", "package q\n");
    assertEquals(list("c/C.kt"), graph().get("a/A.kt"));
  }

  @Test
  void nestedBlockCommentsInKotlinAreSkipped() {
    put("a/A.kt", "package r\n/* outer /* inner */ import q.C */\nclass A\n").put("c/C.kt", "package q\n");
    assertEquals(list(), graph().get("a/A.kt"));
  }

  @Test
  void everyScannedFileIsAKeyEvenInAnySourceSet() {
    put("src/main/java/p/A.java", java("p", "class A {}"))
        .put("src/testFixtures/java/z/F.java", java("z", "class F {}"))
        .put("src/integrationTest/kotlin/z/G.kt", "package z\n");
    Map<String, List<String>> g = graph();
    assertEquals(new TreeSet<>(sources.keySet()), new TreeSet<>(g.keySet()));
    assertEquals(list("src/integrationTest/kotlin/z/G.kt"), g.get("src/testFixtures/java/z/F.java"));
  }

  @Test
  void anUnparseableFileGetsEdgesInBothDirectionsAndANote() {
    put("a/A.java", java("p", "class A {}")).put("b/B.java", java("q", "class B {}")).put("c/Bad.java", java("r", "/* never closed\nclass Bad {}"));
    Map<String, List<String>> g = graph();
    assertEquals(list("a/A.java", "b/B.java"), g.get("c/Bad.java"));
    assertTrue(g.get("a/A.java").contains("c/Bad.java"));
    assertTrue(g.get("b/B.java").contains("c/Bad.java"));
    assertEquals(1, notes.size(), notes.toString());
    assertTrue(notes.get(0).contains("c/Bad.java"), notes.get(0));
  }

  @Test
  void aFileThatIsNotTextIsAFallbackToo() {
    put("a/A.java", java("p", "class A {}")).put("b/Binary.java", null);
    Map<String, List<String>> g = graph();
    assertEquals(list("a/A.java"), g.get("b/Binary.java"));
    assertEquals(list("b/Binary.java"), g.get("a/A.java"));
    assertEquals(1, notes.size());
  }

  @Test
  void outputPathsAreWorkspaceRelativeWithForwardSlashes() throws IOException {
    Path a = root.resolve("src/main/java/p/A.java");
    Files.createDirectories(a.getParent());
    Files.write(a, "package p;\nclass A {}\n".getBytes(StandardCharsets.UTF_8));
    Files.write(root.resolve("src/main/java/p/B.java"), "package p;\nclass B {}\n".getBytes(StandardCharsets.UTF_8));
    Map<String, List<String>> g = PackageGraph.build(PackageGraph.read(root), notes::add);
    assertEquals(new TreeSet<>(list("src/main/java/p/A.java", "src/main/java/p/B.java")), new TreeSet<>(g.keySet()));
    for (String key : g.keySet()) {
      assertFalse(key.contains("\\") || key.startsWith("/") || key.matches("^[A-Za-z]:.*"), key);
      for (String edge : g.get(key)) assertFalse(edge.contains("\\") || edge.startsWith("/") || edge.matches("^[A-Za-z]:.*"), edge);
    }
  }

  @Test
  void readSkipsBuildOutputButKeepsAPackageNamedBuildUnderSrc() throws IOException {
    for (String path : list("build/gen/G.java", "target/classes/T.java", "out/O.java", ".gradle/x/X.java", "module/build/B.java",
        "src/main/java/p/build/Keep.java", "src/main/kotlin/p/Ok.kt", "notes.txt")) {
      Path file = root.resolve(path);
      Files.createDirectories(file.getParent());
      Files.write(file, "package p;\n".getBytes(StandardCharsets.UTF_8));
    }
    Set<String> read = PackageGraph.read(root).keySet();
    assertEquals(new TreeSet<>(list("src/main/java/p/build/Keep.java", "src/main/kotlin/p/Ok.kt")), new TreeSet<>(read));
  }

  @Test
  void anEmptySourceSetIsAnEmptyObject() {
    assertEquals(Map.of(), graph());
    assertEquals("{}", PackageGraph.json(edges()));
  }

  @Test
  void theJsonIsSortedAndEscaped() {
    put("b/B.java", java("p", "class B {}")).put("a/A.java", java("p", "class A {}")).put("c/q\"x.java", java("q", "class Q {}"));
    assertEquals("{\"a/A.java\":[\"b/B.java\"],\"b/B.java\":[\"a/A.java\"],\"c/q\\\"x.java\":[]}", PackageGraph.json(edges()));
  }

  @Test
  void aLargePackageGivesOneEdgePerFileNotOnePerPair() {
    for (int i = 0; i < 2000; i++) put(String.format("p/F%04d.java", i), java("p", "class F" + i + " {}"));
    put("q/User.java", java("q", "import p.F0001;\nclass User {}"));
    Map<String, List<String>> g = edges();
    assertEquals(2001, g.values().stream().mapToInt(List::size).sum());
    assertEquals(list("p/F0000.java"), g.get("q/User.java"));
    assertEquals(2000, reach(g).get("q/User.java").size());
    assertEquals(1999, reach(g).get("p/F1234.java").size());
  }

  @Test
  void anUnparseableFileInALargeTreeStaysLinear() {
    for (int i = 0; i < 1000; i++) put(String.format("p%d/F%d.java", i % 10, i), java("p" + i % 10, "class F" + i + " {}"));
    put("bad/Bad.java", java("r", "/* never closed"));
    Map<String, List<String>> g = graph();
    assertEquals(1000, g.get("bad/Bad.java").size());
    assertTrue(g.get("p3/F3.java").contains("bad/Bad.java"));
    assertTrue(edges().values().stream().mapToInt(List::size).sum() <= 1000 + 2 * 10);
  }

  @Test
  void aByteOrderMarkBeforeThePackageIsDropped() throws IOException {
    Path a = root.resolve("a/Limits.kt");
    Files.createDirectories(a.getParent());
    byte[] text = "package shop\n\nconst val THRESHOLD = 500\n".getBytes(StandardCharsets.UTF_8);
    byte[] withBom = new byte[text.length + 3];
    withBom[0] = (byte) 0xEF;
    withBom[1] = (byte) 0xBB;
    withBom[2] = (byte) 0xBF;
    System.arraycopy(text, 0, withBom, 3, text.length);
    Files.write(a, withBom);
    Files.write(root.resolve("a/Shipping.kt"), "package shop\n\nfun fee() = THRESHOLD\n".getBytes(StandardCharsets.UTF_8));
    sources.putAll(PackageGraph.read(root));
    assertEquals("shop", PackageGraph.packageOf("a/Limits.kt", sources.get("a/Limits.kt")));
    assertEquals(list("a/Limits.kt"), graph().get("a/Shipping.kt"));
    assertEquals(List.of(), notes);
  }

  @Test
  void anAnnotationBeforeThePackageOnTheSameLineKeepsThePackage() {
    put("p/package-info.java", "@NonNullApi package q;\n")
        .put("p/Ann.java", "@javax.annotation.ParametersAreNonnullByDefault(value = 1) package q;\n")
        .put("q/C.java", java("q", "class C {}"));
    Map<String, List<String>> g = graph();
    assertEquals(list("p/package-info.java", "q/C.java"), g.get("p/Ann.java"));
    assertEquals(List.of(), notes);
  }

  @Test
  void aPackageKeywordWithoutAReadableDeclarationIsAFallback() {
    put("a/Odd.java", "package\n  q;\nclass Odd {}").put("b/B.java", java("p", "class B {}"));
    Map<String, List<String>> g = graph();
    assertEquals(list("b/B.java"), g.get("a/Odd.java"));
    assertEquals(list("a/Odd.java"), g.get("b/B.java"));
    assertEquals(1, notes.size(), notes.toString());
    assertTrue(notes.get(0).contains("a/Odd.java"), notes.get(0));
  }

  @Test
  void thePackageWordInAStringOrCommentIsNoDeclaration() {
    put("A.java", "class A { String s = \"package q;\"; } // package r\n").put("B.java", "class B {}");
    assertEquals(list("B.java"), graph().get("A.java"));
    assertEquals(List.of(), notes);
  }

  @Test
  void readSkipsResourceFoldersButKeepsAPackageNamedResources() throws IOException {
    for (String path : list("src/test/resources/fixtures/Broken.java", "src/main/resources/K.kt",
        "src/main/java/com/x/resources/Keep.java", "module/src/test/resources/Gen.java")) {
      Path file = root.resolve(path);
      Files.createDirectories(file.getParent());
      Files.write(file, "package p;\n".getBytes(StandardCharsets.UTF_8));
    }
    assertEquals(new TreeSet<>(list("src/main/java/com/x/resources/Keep.java")), new TreeSet<>(PackageGraph.read(root).keySet()));
  }

  @Test
  void theRepositorysOwnKotlinSourcesEveryFileIsAKeyAndNoFallbackIsUsed() throws IOException {
    Path core = Path.of("").toAbsolutePath().resolve("../../../core/src").normalize();
    assumeTrue(Files.isDirectory(core), "the repository's core module is not next to the listener");
    Map<String, String> read = PackageGraph.read(core);
    assertTrue(read.size() > 20, "expected the core module's sources, got " + read.size());
    sources.putAll(read);
    Map<String, List<String>> g = graph();
    assertEquals(new TreeSet<>(read.keySet()), new TreeSet<>(g.keySet()));
    assertEquals(List.of(), notes);
    assertTrue(g.values().stream().anyMatch(edges -> !edges.isEmpty()));
  }
}
