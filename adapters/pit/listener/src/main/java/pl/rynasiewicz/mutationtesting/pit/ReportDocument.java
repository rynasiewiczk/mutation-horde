package pl.rynasiewicz.mutationtesting.pit;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The mutation-testing-report-schema document (`schemaVersion` 2) the controller reads. */
final class ReportDocument {
  private ReportDocument() {}

  /**
   * @param mutants workspace-relative `/` path to the file's mutant JSON objects, in report order
   * @param source the file's lines, by the same path
   */
  static String json(Path workspaceRoot, Map<String, List<String>> mutants,
      Function<String, List<String>> source) {
    return json(workspaceRoot, mutants, source, null);
  }

  /**
   * With [testFiles] (test source path to test id to name), the document also carries `testFiles` and
   * `testFilesIncomplete: true`: only tests that killed or covered a mutant are listed, and an id that
   * resolves to no single file is absent. Null writes neither key.
   */
  static String json(Path workspaceRoot, Map<String, List<String>> mutants,
      Function<String, List<String>> source, Map<String, Map<String, String>> testFiles) {
    String files = mutants.entrySet().stream()
        .map(e -> Json.str(e.getKey()) + ":{\"language\":" + Json.str(language(e.getKey()))
            + ",\"source\":" + Json.str(String.join("\n", source.apply(e.getKey())))
            + ",\"mutants\":[" + String.join(",", e.getValue()) + "]}")
        .collect(Collectors.joining(","));
    return "{\"schemaVersion\":\"2\",\"thresholds\":{\"high\":80,\"low\":60},"
        + "\"projectRoot\":"
        + Json.str(workspaceRoot.toAbsolutePath().normalize().toString().replace('\\', '/'))
        + ",\"files\":{" + files + "}"
        + (testFiles == null ? "" : ",\"testFiles\":{" + testFilesJson(testFiles) + "},\"testFilesIncomplete\":true")
        + "}";
  }

  private static String testFilesJson(Map<String, Map<String, String>> testFiles) {
    return testFiles.entrySet().stream()
        .map(e -> Json.str(e.getKey()) + ":{\"tests\":[" + e.getValue().entrySet().stream()
            .map(t -> "{\"id\":" + Json.str(t.getKey()) + ",\"name\":" + Json.str(t.getValue()) + "}")
            .collect(Collectors.joining(",")) + "]}")
        .collect(Collectors.joining(","));
  }

  static String language(String path) {
    String ext = path.substring(path.lastIndexOf('.') + 1);
    switch (ext) {
      case "kt": return "kotlin";
      case "java": return "java";
      case "scala": return "scala";
      case "groovy": return "groovy";
      default: return ext;
    }
  }
}
