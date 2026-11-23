package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DescribeTest {
  @TempDir Path root;

  @Test
  void theDocumentDeclaresTheIgnoreFileAsAnInputGlobAndFingerprintsIt() {
    assertEquals(
        "{\"adapter\":{\"id\":\"pit\",\"version\":\"v\"},"
            + "\"sdk\":{\"name\":\"java\",\"version\":\"21\"},\"mutators\":[],\"inputs\":[],"
            + "\"inputGlobs\":[\"mutation-ignore.json\"],\"fingerprint\":{\"ignoreFile\":\"none\"}}",
        Describe.document("v", null, "21", List.of(), List.of(), List.of("mutation-ignore.json"), Map.of("ignoreFile", "none")));
  }

  @Test
  void theIgnoreFileFingerprintIsNoneWhenMissingAHashWhenPresentAndChangesWithItsContent() throws Exception {
    assertEquals("none", Describe.ignoreFingerprint(root));
    Files.writeString(root.resolve("mutation-ignore.json"), "{\"rules\":[]}");
    String first = Describe.ignoreFingerprint(root);
    assertTrue(first.matches("[0-9a-f]{64}"), first);
    assertEquals(first, Describe.ignoreFingerprint(root), "unchanged file, same fingerprint");
    Files.writeString(root.resolve("mutation-ignore.json"), "{\"rules\":[{\"path\":\"a\",\"reason\":\"r\"}]}");
    assertTrue(!first.equals(Describe.ignoreFingerprint(root)), "an edit changes it");
  }

  @Test
  void theEntryPointDeclaresTheIgnoreFileGlobAndItsFingerprint() throws Exception {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    java.io.PrintStream previous = System.out;
    System.setOut(new java.io.PrintStream(out, true, "UTF-8"));
    try {
      Describe.main(new String[] {"--mutators="});
    } finally {
      System.setOut(previous);
    }
    String json = out.toString("UTF-8");
    assertTrue(json.contains("\"inputGlobs\":[\"mutation-ignore.json\"]"), json);
    assertTrue(json.contains("\"fingerprint\":{\"ignoreFile\":\""), json);
  }

  @Test
  void noConfiguredMutatorsMeansPitsDefaults() {
    List<String> defaults = Describe.mutators(List.of());
    assertEquals(List.of("CONDITIONALS_BOUNDARY", "EMPTY_RETURNS", "FALSE_RETURNS", "INCREMENTS",
        "INVERT_NEGS", "MATH", "NEGATE_CONDITIONALS", "NULL_RETURNS", "PRIMITIVE_RETURNS",
        "TRUE_RETURNS", "VOID_METHOD_CALLS"), defaults);
  }

  @Test
  void aConfiguredOverrideIsResolvedAndSorted() {
    assertEquals(List.of("INCREMENTS", "MATH"), Describe.mutators(List.of("MATH", "INCREMENTS")));
  }

  @Test
  void aGroupExpandsToItsMembers() {
    List<String> stronger = Describe.mutators(List.of("STRONGER"));
    assertTrue(stronger.contains("REMOVE_CONDITIONALS_EQUAL_IF"), stronger.toString());
    assertTrue(stronger.contains("MATH"), stronger.toString());
  }

  @Test
  void blankEntriesAreIgnored() {
    assertEquals(List.of("MATH"), Describe.mutators(List.of("", " MATH ")));
  }

  @Test
  void anUnknownMutatorIsRejected() {
    assertThrows(RuntimeException.class, () -> Describe.mutators(List.of("NO_SUCH_MUTATOR")));
  }

  @Test
  void theDocumentHasEveryField() {
    assertEquals(
        "{\"adapter\":{\"id\":\"pit\",\"version\":\"1.0.0+abc\"},"
            + "\"tool\":{\"name\":\"pitest\",\"version\":\"1.30.1\"},"
            + "\"sdk\":{\"name\":\"java\",\"version\":\"21.0.4\"},"
            + "\"mutators\":[\"MATH\"],\"inputs\":[\"pom.xml\"]}",
        Describe.document("1.0.0+abc", "1.30.1", "21.0.4", List.of("MATH"), List.of("pom.xml")));
  }

  @Test
  void anUnknownPitestVersionLeavesTheToolOut() {
    assertEquals(
        "{\"adapter\":{\"id\":\"pit\",\"version\":\"v\"},"
            + "\"sdk\":{\"name\":\"java\",\"version\":\"21\"},\"mutators\":[],\"inputs\":[]}",
        Describe.document("v", null, "21", List.of(), List.of()));
  }

  @Test
  void argsAcceptTheJoinedFormEvenWhenEmpty() {
    assertEquals(List.of("MATH"), Describe.Args.parse(new String[] {"--mutators=MATH"}).mutators);
    assertEquals(List.of(), Describe.Args.parse(new String[] {"--mutators=", "--input", "a"}).mutators);
  }

  @Test
  void argsSplitMutatorsAndInputs() {
    Describe.Args args = Describe.Args.parse(new String[] {"--mutators", "MATH,INCREMENTS", "--input", "a", "--input", "b"});
    assertEquals(List.of("MATH", "INCREMENTS"), args.mutators);
    assertEquals(List.of("a", "b"), args.inputs);
  }
}
