package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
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
  private List<String> preferred = List.of("");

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

  private TestFiles files() {
    return new TestFiles(sources, name -> classes.get(name), preferred);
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

  @Test
  void theSameFqnInTwoModulesPrefersTheCurrentModule() {
    cls("shop.MT", "MT.java").src("m1/src/test/java/shop/MT.java", "shop").src("m2/src/test/java/shop/MT.java", "shop");
    preferred = List.of("m2");
    assertEquals("m2/src/test/java/shop/MT.java", files().pathOf("shop.MT.t"));
    preferred = List.of();
    assertNull(files().pathOf("shop.MT.t"));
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

  @Test
  void moduleRootsAreTheDirectoriesAboveEachSourceRoot() {
    Path ws = Path.of("/ws").toAbsolutePath();
    assertEquals(List.of("m1", ""), TestFiles.moduleRoots(ws, List.of(ws.resolve("m1/src/main/java"), ws.resolve("lib"))));
  }
}
