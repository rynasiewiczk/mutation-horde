package spike.pit;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.pitest.mutationtest.ClassMutationResults;
import org.pitest.mutationtest.ListenerArguments;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.MutationResultListener;
import org.pitest.mutationtest.MutationResultListenerFactory;

/**
 * Spike: output format CONTROLLER_EVENTS. Emits mutantTested per mutant as PIT hands results
 * over, then writes the report-schema document and runFinished at the end of the run.
 */
public final class EventsListenerFactory implements MutationResultListenerFactory {
  @Override
  public MutationResultListener getListener(Properties props, ListenerArguments args) {
    Mutants.open(args.data());
    Path root = Path.of(props.getProperty("workspaceRoot", "."));
    Path report = Path.of(props.getProperty("reportPath", "build/mutation-report.json"));
    Collection<Path> sourceDirs = args.data().getSourcePaths();
    Map<String, List<String>> byFile = new TreeMap<>();
    return new MutationResultListener() {
      private int batch;

      @Override
      public void runStart() {}

      @Override
      public void handleMutationResult(ClassMutationResults results) {
        batch++;
        for (MutationResult r : results.getMutations()) {
          String path = Mutants.path(r.getDetails(), sourceDirs, root);
          String mutant = Mutants.mutant(r.getDetails(), Optional.of(r), root, path);
          byFile.computeIfAbsent(path, k -> new ArrayList<>()).add(mutant);
          Mutants.emit("{\"type\":\"mutantTested\",\"t\":" + System.currentTimeMillis()
              + ",\"batch\":" + batch + ",\"file\":" + Json.str(path) + ",\"mutant\":" + mutant
              + "}");
        }
      }

      @Override
      public void runEnd() {
        String files = byFile.entrySet().stream()
            .map(e -> Json.str(e.getKey()) + ":{\"language\":\"kotlin\",\"source\":"
                + Json.str(String.join("\n", Mutants.lines(root, e.getKey())))
                + ",\"mutants\":[" + String.join(",", e.getValue()) + "]}")
            .collect(Collectors.joining(","));
        String doc = "{\"schemaVersion\":\"2\",\"thresholds\":{\"high\":80,\"low\":60},"
            + "\"projectRoot\":" + Json.str(root.toAbsolutePath().normalize().toString()
                .replace('\\', '/'))
            + ",\"files\":{" + files + "}}";
        try {
          Files.createDirectories(report.toAbsolutePath().getParent());
          Files.writeString(report, doc, StandardCharsets.UTF_8);
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
        Mutants.emit("{\"type\":\"runFinished\",\"t\":" + System.currentTimeMillis()
            + ",\"report\":" + Json.str(report.toString().replace('\\', '/')) + "}");
      }
    };
  }

  @Override
  public String name() {
    return "CONTROLLER_EVENTS";
  }

  @Override
  public String description() {
    return "Mutation controller events and report-schema report";
  }
}
