package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

  private Map<String, List<String>> graph() {
    return PackageGraph.build(sources, notes::add);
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
    assertEquals("{}", PackageGraph.json(graph()));
  }

  @Test
  void theJsonIsSortedAndEscaped() {
    put("b/B.java", java("p", "class B {}")).put("a/A.java", java("p", "class A {}")).put("c/q\"x.java", java("q", "class Q {}"));
    assertEquals("{\"a/A.java\":[\"b/B.java\"],\"b/B.java\":[\"a/A.java\"],\"c/q\\\"x.java\":[]}", PackageGraph.json(graph()));
  }

  @Test
  void theRepositorysOwnKotlinSourcesEveryFileIsAKeyAndNoFallbackIsUsed() throws IOException {
    Path core = Path.of("").toAbsolutePath().resolve("../../../core/src").normalize();
    assumeTrue(Files.isDirectory(core), "the repository's core module is not next to the listener");
    Map<String, String> read = PackageGraph.read(core);
    assertTrue(read.size() > 20, "expected the core module's sources, got " + read.size());
    List<String> fallback = new ArrayList<>();
    Map<String, List<String>> g = PackageGraph.build(read, fallback::add);
    assertEquals(new TreeSet<>(read.keySet()), new TreeSet<>(g.keySet()));
    assertEquals(List.of(), fallback);
    assertTrue(g.values().stream().anyMatch(edges -> !edges.isEmpty()));
  }
}
