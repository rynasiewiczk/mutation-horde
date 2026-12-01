package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

class TestFilesTest {
  private final Map<String, String> sources = new LinkedHashMap<>();
  private final Map<String, byte[]> classes = new HashMap<>();
  private final Path ws = Path.of("/ws").toAbsolutePath();
  private final Map<String, Path> locations = new HashMap<>();
  private final List<String> requested = new ArrayList<>();

  /** A class file for [javaName] whose `SourceFile` attribute is [sourceFile] (none when null). */
  private TestFilesTest cls(String javaName, String sourceFile) {
    ClassWriter w = new ClassWriter(0);
    w.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, javaName.replace('.', '/'), null, "java/lang/Object", null);
    if (sourceFile != null) w.visitSource(sourceFile, null);
    w.visitEnd();
    classes.put(javaName, w.toByteArray());
    return this;
  }

  private TestFilesTest src(String path, String pkg) {
    sources.put(path, (pkg.isEmpty() ? "" : "package " + pkg + "\n") + "class X {}");
    return this;
  }

  /** Where the class file of [javaName] lives, workspace-relative. */
  private TestFilesTest at(String javaName, String workspaceRelative) {
    locations.put(javaName, ws.resolve(workspaceRelative));
    return this;
  }

  private TestFiles files() {
    return new TestFiles(ws, sources, name -> {
      requested.add(name);
      return classes.get(name);
    }, locations::get);
  }

  private static String junit5(String fqn, String rest) {
    return fqn + ".[engine:junit-jupiter]/[class:" + fqn + "]/" + rest;
  }

  private static final String T = "m/src/test/java/shop/";

  @Test
  void aJunit5MethodIdResolvesToTheClassSourceFile() {
    cls("shop.ShippingTest", "ShippingTest.java").src(T + "ShippingTest.java", "shop");
    assertEquals(T + "ShippingTest.java", files().pathOf(junit5("shop.ShippingTest", "[method:fee()]")));
  }

  @Test
  void aNestedClassIdResolvesToTheOuterClassFile() {
    cls("shop.OuterTest$Inner", "OuterTest.java").src(T + "OuterTest.java", "shop");
    String id = "shop.OuterTest$Inner.[engine:junit-jupiter]/[class:shop.OuterTest]/[nested-class:Inner]/[method:x()]";
    assertEquals(T + "OuterTest.java", files().pathOf(id));
    assertEquals("shop.OuterTest$Inner", files().fqn(id));
    assertEquals(T + "OuterTest.java", files().pathOf("shop.OuterTest$Inner.x"));
  }

  @Test
  void parameterizedAndDynamicIdsWithDotsInsideResolve() {
    cls("shop.PTest", "PTest.java").src(T + "PTest.java", "shop");
    assertEquals(T + "PTest.java", files().pathOf(
        junit5("shop.PTest", "[test-template:p(java.lang.String)]/[test-template-invocation:#1]")));
    assertEquals(T + "PTest.java", files().pathOf(junit5("shop.PTest", "[test-factory:f()]/[dynamic-test:#2]")));
  }

  @Test
  void aJunit4IdUsesTheLongestDottedPrefixThatIsAClass() {
    cls("shop.FooTest", "FooTest.java").src(T + "FooTest.java", "shop");
    assertEquals(T + "FooTest.java", files().pathOf("shop.FooTest.test(shop.FooTest)"));
    assertEquals(T + "FooTest.java", files().pathOf("shop.FooTest.test[0](shop.FooTest)"));
    assertEquals("shop.FooTest", files().fqn("shop.FooTest.test[0](shop.FooTest)"));
  }

  @Test
  void aTestNgIdUsesItsOwnShapeAndResolves() {
    cls("shop.NgTest", "NgTest.java").src(T + "NgTest.java", "shop");
    assertEquals(T + "NgTest.java", files().pathOf("shop.NgTest.method"));
    assertEquals(T + "NgTest.java", files().pathOf("shop.NgTest.method(java.lang.String)"));
  }

  @Test
  void aKotlinClassInAFileWithAnotherNameResolvesThroughSourceFile() {
    cls("shop.KTest", "Tests.kt").src("m/src/test/kotlin/shop/Tests.kt", "shop");
    assertEquals("m/src/test/kotlin/shop/Tests.kt", files().pathOf("shop.KTest.works"));
  }

  @Test
  void aKotlinFileFacadeAndAJvmNameFacadeResolveToTheirFile() {
    cls("shop.FooTestKt", "FooTest.kt").cls("shop.Util", "FooTest.kt").src("m/src/test/kotlin/shop/FooTest.kt", "shop");
    assertEquals("m/src/test/kotlin/shop/FooTest.kt", files().pathOf("shop.FooTestKt.t"));
    assertEquals("m/src/test/kotlin/shop/FooTest.kt", files().pathOf("shop.Util.t"));
  }

  @Test
  void anInheritedMethodResolvesToTheConcreteClassNotTheBase() {
    cls("shop.ConcreteTest", "ConcreteTest.java").cls("base.BaseTest", "BaseTest.java")
        .src(T + "ConcreteTest.java", "shop").src("m/src/test/java/base/BaseTest.java", "base");
    assertEquals(T + "ConcreteTest.java", files().pathOf(junit5("shop.ConcreteTest", "[method:inherited()]")));
  }

  @Test
  void theDefaultPackageResolves() {
    cls("DefaultTest", "DefaultTest.java").src("m/src/test/java/DefaultTest.java", "");
    assertEquals("m/src/test/java/DefaultTest.java", files().pathOf("DefaultTest.t"));
  }

  @Test
  void theSameSimpleNameInTwoPackagesResolvesByPackage() {
    cls("a.FooTest", "FooTest.java").cls("b.FooTest", "FooTest.java")
        .src("m/src/test/java/a/FooTest.java", "a").src("m/src/test/java/b/FooTest.java", "b");
    assertEquals("m/src/test/java/a/FooTest.java", files().pathOf("a.FooTest.t"));
    assertEquals("m/src/test/java/b/FooTest.java", files().pathOf("b.FooTest.t"));
  }

  @Test
  void theSamePackageInTwoTestRootsLeavesTheIdUnlisted() {
    cls("shop.ST", "ST.java").src("m/src/test/java/shop/ST.java", "shop").src("m/src/testFixtures/java/shop/ST.java", "shop");
    assertNull(files().pathOf("shop.ST.t"));
  }

  private TestFilesTest sameFqnIn(String... modules) {
    cls("shop.MT", "MT.java");
    for (String m : modules) src((m.isEmpty() ? "" : m + "/") + "src/test/java/shop/MT.java", "shop");
    return this;
  }

  @Test
  void theSameFqnInTwoModulesPicksTheOneThatBuiltTheClass() {
    sameFqnIn("app", "app-it").at("shop.MT", "app-it/target/test-classes");
    assertEquals("app-it/src/test/java/shop/MT.java", files().pathOf("shop.MT.t"));
  }

  @Test
  void aLocationOutsideTheWorkspaceWithTwoMatchesLeavesTheIdUnlisted() {
    sameFqnIn("app", "app-it");
    locations.put("shop.MT", Path.of("/elsewhere/classes").toAbsolutePath());
    assertNull(files().pathOf("shop.MT.t"));
  }

  @Test
  void oneMatchInAModuleThatDidNotBuildTheClassIsUnlisted() {
    sameFqnIn("app").at("shop.MT", "app-it/target/test-classes");
    assertNull(files().pathOf("shop.MT.t"));
  }

  @Test
  void nestedModulesPickTheDeepestOneContainingTheLocation() {
    sameFqnIn("a", "a/b").at("shop.MT", "a/b/target/test-classes");
    assertEquals("a/b/src/test/java/shop/MT.java", files().pathOf("shop.MT.t"));
    locations.put("shop.MT", ws.resolve("a/target/test-classes"));
    assertEquals("a/src/test/java/shop/MT.java", files().pathOf("shop.MT.t"));
  }

  @Test
  void aModuleRootMatchesOnWholeSegmentsOnly() {
    sameFqnIn("app", "app-it").at("shop.MT", "app/target/test-classes");
    assertEquals("app/src/test/java/shop/MT.java", files().pathOf("shop.MT.t"));
  }

  @Test
  void anUnknownLocationWithOneMatchIsReturnedAndWithTwoIsNot() {
    sameFqnIn("app");
    assertEquals("app/src/test/java/shop/MT.java", files().pathOf("shop.MT.t"));
    src("lib/src/test/java/shop/MT.java", "shop");
    assertNull(files().pathOf("shop.MT.t"));
  }

  @Test
  void aModuleWithNoSrcSegmentHasTheEmptyRootAndLosesToADeeperOne() {
    sameFqnIn("", "app").at("shop.MT", "app/target/test-classes");
    assertEquals("app/src/test/java/shop/MT.java", files().pathOf("shop.MT.t"));
    locations.put("shop.MT", ws.resolve("target/test-classes"));
    assertEquals("src/test/java/shop/MT.java", files().pathOf("shop.MT.t"));
  }

  @Test
  void aJarUrlIsCutAtTheBangAndDecoded() throws Exception {
    java.net.URL jar = new java.net.URL("jar:file:/ws/my%20app/target/t.jar!/shop/MT.class");
    assertEquals(Path.of("/ws/my app/target/t.jar").toAbsolutePath(), ClassLocation.locate(jar).toAbsolutePath());
    assertEquals(Path.of("/ws/a/MT.class").toAbsolutePath(), ClassLocation.locate(new java.net.URL("file:/ws/a/MT.class")).toAbsolutePath());
    assertEquals(Path.of("C:\\my app\\t.jar"), ClassLocation.locate(new java.net.URL("jar:file:C:\\my app\\t.jar!/shop/MT.class")));
    assertNull(ClassLocation.locate(null));
    assertNull(ClassLocation.locate(new java.net.URL("http://x/y.class")));
  }

  @Test
  void moduleRootIsWhatPrecedesTheFirstSrcSegment() {
    assertEquals("m1", TestFiles.moduleRoot("m1/src/test/java/A.java"));
    assertEquals("a/b", TestFiles.moduleRoot("a/b/src/test/kotlin/A.kt"));
    assertEquals("", TestFiles.moduleRoot("src/test/java/A.java"));
    assertEquals("", TestFiles.moduleRoot("lib/A.java"));
  }

  @Test
  void eachClassNameIsRequestedOnceAcrossManyIdsMissesIncluded() {
    cls("shop.PTest", "PTest.java").src(T + "PTest.java", "shop");
    List<String> ids = List.of("shop.PTest.a", "shop.PTest.b(shop.PTest)", "shop.PTest.c[1.5]", "shop.Gone.x", "shop.Gone.y",
        junit5("shop.PTest", "[method:m()]"));
    files().group(ids);
    assertEquals(new java.util.TreeSet<>(requested).size(), requested.size(), requested.toString());
    assertEquals(java.util.Set.of("shop.PTest", "shop.Gone", "shop"), new java.util.TreeSet<>(requested));
  }

  @Test
  void aBracketedMethodPartIsNeverProbedAsAClassName() {
    cls("shop.PTest", "PTest.java").src(T + "PTest.java", "shop");
    TestFiles index = files();
    assertEquals("shop.PTest", index.fqn("shop.PTest.test[1.5]"));
    assertEquals("shop.PTest", index.fqn("shop.PTest.test(java.lang.String)"));
    assertEquals(0, requested.stream().filter(n -> n.contains("[") || n.contains("(")).count());
  }

  @Test
  void onlyCandidateFilesAreReadAndSrcMainIsNeverIndexed() {
    cls("shop.PTest", "PTest.java").src(T + "PTest.java", "shop").src(T + "Other.java", "shop")
        .src("m/src/main/java/shop/PTest.java", "shop");
    List<String> read = new ArrayList<>();
    TestFiles index = new TestFiles(ws, sources.keySet(), path -> {
      read.add(path);
      return sources.get(path);
    }, name -> classes.get(name), name -> null);
    assertEquals(T + "PTest.java", index.pathOf("shop.PTest.t"));
    assertEquals(List.of(T + "PTest.java"), read);
  }

  @Test
  void aCandidateThatCannotBeReadIsExcluded() {
    cls("shop.PTest", "PTest.java").src(T + "PTest.java", "shop");
    TestFiles index = new TestFiles(ws, sources.keySet(), path -> {
      throw new java.io.IOException("x");
    }, name -> classes.get(name), name -> null);
    assertNull(index.pathOf("shop.PTest.t"));
  }

  @Test
  void aCandidateWithInvalidTextOrAnUnreadablePackageLineIsExcluded() {
    cls("shop.PTest", "PTest.java").cls("shop.QTest", "QTest.java").src(T + "PTest.java", "shop");
    sources.put(T + "QTest.java", "/* package shop; unterminated");
    sources.put("m/src/test/java/shop/Bad/PTest.java", null);
    assertEquals(T + "PTest.java", files().pathOf("shop.PTest.t"));
    assertNull(files().pathOf("shop.QTest.t"));
  }

  @Test
  void aSourceFileMatchIsCaseSensitive() {
    cls("shop.PTest", "PTest.java").src(T + "ptest.java", "shop");
    assertNull(files().pathOf("shop.PTest.t"));
  }

  /** The straightforward algorithm `group` replaced: every source scanned for every class, no caches. */
  private Map<String, Map<String, String>> oracle(List<String> ids) {
    Map<String, Map<String, String>> byPath = new java.util.TreeMap<>();
    Map<String, String> fqnOf = new java.util.TreeMap<>();
    for (String id : new java.util.TreeSet<>(ids)) {
      String fqn = oracleFqn(id);
      String sf = fqn == null ? null : oracleSourceFile(fqn);
      if (sf == null) continue;
      String outer = fqn.indexOf('$') < 0 ? fqn : fqn.substring(0, fqn.indexOf('$'));
      String pkg = outer.contains(".") ? outer.substring(0, outer.lastIndexOf('.')) : "";
      List<String> matches = new ArrayList<>();
      for (Map.Entry<String, String> s : sources.entrySet()) {
        String path = s.getKey();
        if (path.contains("src/main/")) continue;
        if (pkg.equals(PackageGraph.packageOf(path, s.getValue())) && (path.equals(sf) || path.endsWith("/" + sf))) matches.add(path);
      }
      if (matches.size() != 1) continue;
      fqnOf.put(id, fqn);
      byPath.computeIfAbsent(matches.get(0), k -> new java.util.TreeMap<>())
          .put(id, id.length() > fqn.length() + 1 ? id.substring(fqn.length() + 1) : id);
    }
    for (Map<String, String> names : byPath.values()) {
      Map<String, Integer> count = new java.util.TreeMap<>();
      names.values().forEach(n -> count.merge(n, 1, Integer::sum));
      for (Map.Entry<String, String> e : names.entrySet()) {
        if (count.get(e.getValue()) > 1) {
          String f = fqnOf.get(e.getKey());
          e.setValue(f.lastIndexOf('.') < 0 ? e.getKey() : e.getKey().substring(f.lastIndexOf('.') + 1));
        }
      }
    }
    return byPath;
  }

  private String oracleFqn(String id) {
    int engine = id.indexOf(".[engine:");
    if (engine >= 0) return classes.containsKey(id.substring(0, engine)) ? id.substring(0, engine) : null;
    for (int dot = id.lastIndexOf('.'); dot > 0; dot = id.lastIndexOf('.', dot - 1)) {
      if (classes.containsKey(id.substring(0, dot))) return id.substring(0, dot);
    }
    return null;
  }

  private String oracleSourceFile(String fqn) {
    String[] name = new String[1];
    new org.objectweb.asm.ClassReader(classes.get(fqn)).accept(new org.objectweb.asm.ClassVisitor(Opcodes.ASM9) {
      @Override
      public void visitSource(String source, String debug) {
        name[0] = source;
      }
    }, org.objectweb.asm.ClassReader.SKIP_CODE);
    return name[0];
  }

  @Test
  void groupGivesTheSameOutputAsTheStraightforwardAlgorithm() {
    cls("shop.OT", "OT.java").cls("shop.OT$A", "OT.java").cls("shop.OT$B", "OT.java").cls("shop.KTest", "Tests.kt")
        .cls("shop.PTest", "PTest.java").cls("a.FooTest", "FooTest.java").cls("b.FooTest", "FooTest.java")
        .cls("shop.Twice", "Twice.java").cls("shop.NoSf", null)
        .src(T + "OT.java", "shop").src("m/src/test/kotlin/shop/Tests.kt", "shop").src(T + "PTest.java", "shop")
        .src("m/src/test/java/a/FooTest.java", "a").src("m/src/test/java/b/FooTest.java", "b")
        .src(T + "Twice.java", "shop").src("m2/src/test/java/shop/Twice.java", "shop").src(T + "NoSf.java", "shop")
        .src("m/src/main/java/shop/PTest.java", "shop");
    List<String> ids = List.of("shop.OT$A.t", "shop.OT$B.t", "shop.OT.t", "shop.KTest.works", "shop.Twice.t",
        "shop.NoSf.t", "shop.Missing.t", "a.FooTest.t", "b.FooTest.t(b.FooTest)", "shop.PTest.t[0]", "shop.PTest.t[1.5]",
        "shop.OT.m(shop.OT$A)",
        junit5("shop.PTest", "[test-template:p(java.lang.String)]/[test-template-invocation:#1]"),
        junit5("shop.PTest", "[method:fee()]"), "[engine:foo]/[x:y]");
    assertEquals(oracle(ids), files().group(ids));
  }

  @Test
  void aMainSourceWithTheSamePackageAndNameIsNotATestSource() {
    cls("shop.MT", "MT.java").src("m/src/main/java/shop/MT.java", "shop").src("m/src/test/java/shop/MT.java", "shop");
    assertEquals("m/src/test/java/shop/MT.java", files().pathOf("shop.MT.t"));
  }

  @Test
  void aClassWithoutASourceFileAttributeIsUnlisted() {
    cls("shop.NoSf", null).src(T + "NoSf.java", "shop");
    assertNull(files().pathOf("shop.NoSf.t"));
  }

  @Test
  void aClassFileThatIsGoneIsUnlisted() {
    src(T + "Gone.java", "shop");
    assertNull(files().pathOf("shop.Gone.t"));
    assertNull(files().pathOf(junit5("shop.Gone", "[method:t()]")));
  }

  @Test
  void groovyAndCucumberIdsAreUnlisted() {
    cls("shop.FooSpec", "FooSpec.groovy").src(T + "FooSpec.java", "shop");
    assertNull(files().pathOf("shop.FooSpec.[engine:spock]/[spec:shop.FooSpec]/[feature:f]"));
    assertNull(files().pathOf("Checkout feature.[engine:cucumber]/[feature:x.feature]/[scenario:1]"));
  }

  @Test
  void noMatchingSourceAndNoFqnPrefixAreUnlisted() {
    cls("shop.Orphan", "Orphan.java").cls("shop.Twice", "Twice.java")
        .src(T + "Twice.java", "shop").src("m/src/test/java/other/Twice.java", "shop");
    assertNull(files().pathOf("shop.Orphan.t"));
    assertNull(files().pathOf("shop.Twice.t"));
    assertNull(files().pathOf("[engine:foo]/[x:y]"));
    assertNull(files().fqn("[engine:foo]/[x:y]"));
  }

  @Test
  void windowsSeparatorsInSourcePathsAreNormalised() {
    cls("shop.WTest", "WTest.java").src("m\\src\\test\\java\\shop\\WTest.java", "shop");
    assertEquals("m/src/test/java/shop/WTest.java", files().pathOf("shop.WTest.t"));
  }

  @Test
  void aPackageStatementInsideACommentIsNotTheDeclaredPackage() {
    cls("shop.CTest", "CTest.java");
    sources.put(T + "CTest.java", "// package other;\npackage shop;\nclass CTest {}");
    assertEquals(T + "CTest.java", files().pathOf("shop.CTest.t"));
  }

  @Test
  void groupingListsEachIdOnceUnderItsFileWithAFileUniqueName() {
    cls("shop.OT", "OT.java").cls("shop.OT$A", "OT.java").cls("shop.OT$B", "OT.java").src(T + "OT.java", "shop");
    Map<String, Map<String, String>> g = files().group(List.of("shop.OT$A.t", "shop.OT$B.t", "shop.OT.t",
        "shop.OT$A.t", "shop.Missing.t"));
    assertEquals(1, g.size());
    Map<String, String> names = g.get(T + "OT.java");
    assertEquals(3, names.size());
    assertEquals(3, names.values().stream().distinct().count());
    assertNotEquals(names.get("shop.OT$A.t"), names.get("shop.OT$B.t"));
  }

  @Test
  void groupingKeepsTheIdWithoutItsFqnPrefixAsTheNameWhenItIsUnique() {
    cls("shop.ShippingTest", "ShippingTest.java").src(T + "ShippingTest.java", "shop");
    String id = junit5("shop.ShippingTest", "[method:fee()]");
    assertEquals("[engine:junit-jupiter]/[class:shop.ShippingTest]/[method:fee()]", files().group(List.of(id))
        .get(T + "ShippingTest.java").get(id));
  }

  @Test
  void collidingNamesFallBackToTheIdWithoutItsPackage() {
    cls("shop.OT", "OT.java").cls("shop.OT$A", "OT.java").cls("shop.OT$B", "OT.java").src(T + "OT.java", "shop");
    Map<String, String> names = files().group(List.of("shop.OT$A.t", "shop.OT$B.t", "shop.OT.t")).get(T + "OT.java");
    assertEquals("OT$A.t", names.get("shop.OT$A.t"));
    assertEquals("OT$B.t", names.get("shop.OT$B.t"));
    assertEquals("OT.t", names.get("shop.OT.t"));
  }

  @Test
  void aClassNameResolvesToItsSourceFileThroughSourceFile() {
    cls("shop.KTest", "Tests.kt").cls("shop.KTest$Inner", "Tests.kt").src("m/src/test/kotlin/shop/Tests.kt", "shop");
    assertEquals("m/src/test/kotlin/shop/Tests.kt", files().pathOfClass("shop.KTest"));
    assertEquals("m/src/test/kotlin/shop/Tests.kt", files().pathOfClass("shop.KTest$Inner"));
    assertNull(files().pathOfClass("shop.Unknown"));
  }

  @Test
  void aNameInTestFilesIsTheFormTheFlakyBaselineUses() {
    cls("shop.PTest", "PTest.java").src(T + "PTest.java", "shop");
    String id = junit5("shop.PTest", "[method:t()]");
    assertEquals(JUnitXml.killedBy("shop.PTest", "t"), files().group(List.of(id)).get(T + "PTest.java").get(id));
  }

  @Test
  void invocationIdsOfOneTemplateGetDistinctNames() {
    cls("shop.PTest", "PTest.java").src(T + "PTest.java", "shop");
    String one = junit5("shop.PTest", "[test-template:p(int)]/[test-template-invocation:#1]");
    String two = junit5("shop.PTest", "[test-template:p(int)]/[test-template-invocation:#2]");
    Map<String, String> names = files().group(List.of(one, two)).get(T + "PTest.java");
    assertNotEquals(names.get(one), names.get(two));
  }
}
