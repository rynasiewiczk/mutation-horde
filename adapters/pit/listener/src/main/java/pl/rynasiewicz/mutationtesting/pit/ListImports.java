package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * The protocol's `listImports` command for PIT: prints the package-level import graph of the workspace's `.java` and
 * `.kt` files (see {@link PackageGraph}) as one JSON object, so the controller can reuse results of unchanged files and
 * mark a file's dependants Outdated when an imported package changes. It reads sources only: nothing is compiled, and
 * neither PIT nor a build tool runs.
 *
 * <pre>java -cp pit-listener.jar pl.rynasiewicz.mutationtesting.pit.ListImports --workspace DIR</pre>
 *
 * <p>Exit 0 prints the graph; 64 is a usage error and 1 a failure to read the workspace, both with nothing on stdout.
 * A source file it cannot parse is not a failure: it is named on stderr and gets edges to every file.
 */
public final class ListImports {
  private ListImports() {}

  public static void main(String[] argv) {
    System.exit(run(argv, new PrintStream(System.out, true, StandardCharsets.UTF_8), new PrintStream(System.err, true, StandardCharsets.UTF_8)));
  }

  static int run(String[] argv, PrintStream out, PrintStream err) {
    String workspace = null;
    for (int i = 0; i < argv.length; i++) {
      if (argv[i].equals("--workspace")) {
        if (i + 1 >= argv.length) return usage(err, "--workspace needs a value");
        workspace = argv[++i];
      } else if (argv[i].startsWith("--workspace=")) {
        workspace = argv[i].substring("--workspace=".length());
      } else {
        return usage(err, "unknown argument " + argv[i]);
      }
    }
    if (workspace == null) return usage(err, "--workspace is required");
    Path root = Paths.get(workspace).toAbsolutePath().normalize();
    if (!Files.isDirectory(root)) {
      err.println("list imports: the workspace " + workspace + " is not a directory");
      return 1;
    }
    Map<String, List<String>> graph;
    try {
      graph = PackageGraph.build(PackageGraph.read(root), err::println);
    } catch (IOException | RuntimeException e) {
      err.println("list imports: could not read " + workspace + ": " + e);
      return 1;
    }
    out.println(PackageGraph.json(graph));
    return 0;
  }

  private static int usage(PrintStream err, String problem) {
    err.println("list imports: " + problem);
    err.println("usage: ListImports --workspace DIR");
    return 64;
  }
}
