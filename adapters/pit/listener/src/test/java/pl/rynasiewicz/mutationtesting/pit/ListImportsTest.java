package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ListImportsTest {
  @TempDir Path root;

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();

  private int run(String... argv) {
    return ListImports.run(argv, new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
  }

  private String stdout() {
    return new String(out.toByteArray(), StandardCharsets.UTF_8);
  }

  private void write(String path, String text) throws IOException {
    Path file = root.resolve(path);
    Files.createDirectories(file.getParent());
    Files.write(file, text.getBytes(StandardCharsets.UTF_8));
  }

  /** The contract of the controller's ImportGraph.parse: a JSON object of path to a list of paths, all workspace relative with `/`. */
  private static Map<String, List<String>> parseLikeTheController(String json) {
    Map<String, List<String>> graph = new java.util.LinkedHashMap<>();
    Matcher entry = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\":\\[((?:\"(?:[^\"\\\\]|\\\\.)*\"(?:,\"(?:[^\"\\\\]|\\\\.)*\")*)?)\\]").matcher(json);
    assertTrue(json.startsWith("{") && json.endsWith("}"), json);
    while (entry.find()) {
      List<String> edges = new ArrayList<>();
      Matcher item = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(entry.group(2));
      while (item.find()) edges.add(item.group(1));
      graph.put(entry.group(1), edges);
    }
    for (Map.Entry<String, List<String>> e : graph.entrySet()) {
      assertWorkspaceRelative(e.getKey());
      e.getValue().forEach(ListImportsTest::assertWorkspaceRelative);
    }
    return graph;
  }

  private static void assertWorkspaceRelative(String path) {
    assertFalse(path.isEmpty() || path.contains("\\") || path.startsWith("/") || (path.length() > 1 && path.charAt(1) == ':'), path);
  }

  @Test
  void printsTheGraphOfTheWorkspaceWithoutCompilingAnything() throws IOException {
    write("src/main/java/shop/Cart.java", "package shop;\nimport shop.pricing.Price;\nclass Cart {}\n");
    write("src/main/java/shop/pricing/Price.java", "package shop.pricing;\nclass Price {}\n");
    write("src/test/java/shop/CartTest.java", "package shop;\nclass CartTest {}\n");
    assertFalse(Files.exists(root.resolve("target")) || Files.exists(root.resolve("build")), "nothing is built first");

    assertEquals(0, run("--workspace", root.toString()), err.toString());

    Map<String, List<String>> graph = parseLikeTheController(stdout().trim());
    assertEquals(
        new TreeSet<>(List.of("src/main/java/shop/Cart.java", "src/main/java/shop/pricing/Price.java", "src/test/java/shop/CartTest.java")),
        new TreeSet<>(graph.keySet()));
    assertEquals(List.of("src/main/java/shop/pricing/Price.java", "src/test/java/shop/CartTest.java"), graph.get("src/main/java/shop/Cart.java"));
    assertEquals("", err.toString());
    assertFalse(Files.exists(root.resolve("target")) || Files.exists(root.resolve("build")), "nothing was written");
  }

  @Test
  void acceptsTheEqualsFormOfTheWorkspaceFlag() throws IOException {
    write("A.java", "class A {}\n");
    assertEquals(0, run("--workspace=" + root), err.toString());
    assertEquals("{\"A.java\":[]}", stdout().trim());
  }

  @Test
  void aSourceItCannotParseIsNamedOnStderrAndGetsEdgesBothWays() throws IOException {
    write("src/A.java", "package p;\nclass A {}\n");
    write("src/Bad.java", "package q;\n/* never closed\n");
    assertEquals(0, run("--workspace", root.toString()));
    Map<String, List<String>> graph = parseLikeTheController(stdout().trim());
    assertEquals(List.of("src/A.java"), graph.get("src/Bad.java"));
    assertEquals(List.of("src/Bad.java"), graph.get("src/A.java"));
    assertTrue(err.toString().contains("src/Bad.java"), err.toString());
  }

  @Test
  void anEmptyWorkspaceIsAnEmptyObject() {
    assertEquals(0, run("--workspace", root.toString()));
    assertEquals("{}", stdout().trim());
  }

  @Test
  void aMissingWorkspaceFlagOrDirectoryIsAnErrorWithNoGraphOnStdout() {
    assertEquals(64, run());
    assertEquals("", stdout());
    assertTrue(err.toString().contains("--workspace"), err.toString());
    out.reset();
    err.reset();
    assertEquals(64, run("--workspace"));
    assertEquals("", stdout());
    out.reset();
    err.reset();
    assertEquals(1, run("--workspace", root.resolve("nowhere").toString()));
    assertEquals("", stdout());
    assertTrue(err.toString().contains("nowhere"), err.toString());
  }

  @Test
  void theGraphKeysCoverEveryFileTheValidationFixtureReportsMutantsIn() throws IOException {
    Path fixture = Path.of("").toAbsolutePath().resolve("../../../validation/jvm").normalize();
    assumeTrue(Files.isDirectory(fixture.resolve("src/main/java")), "the validation fixture is not next to the listener");
    assertEquals(0, run("--workspace", fixture.toString()), err.toString());
    Map<String, List<String>> graph = parseLikeTheController(stdout().trim());
    Set<String> keys = graph.keySet();
    try (var sources = Files.walk(fixture.resolve("src"))) {
      sources.filter(p -> p.toString().endsWith(".java")).forEach(p ->
          assertTrue(keys.contains(fixture.relativize(p).toString().replace('\\', '/')), p + " is not a key of " + keys));
    }
    assertTrue(keys.contains("src/main/java/shop/Checkout.java"), keys.toString());
    assertTrue(keys.stream().anyMatch(k -> k.startsWith("src/test/java/")), "the tests are keys too: " + keys);
  }
}
