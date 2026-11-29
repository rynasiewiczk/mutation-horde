package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeMap;
import org.pitest.mutationtest.ClassMutationResults;
import org.pitest.mutationtest.DetectionStatus;
import org.pitest.mutationtest.ListenerArguments;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.MutationResultListener;
import org.pitest.mutationtest.MutationResultListenerFactory;

/**
 * Output format `CONTROLLER_EVENTS`: `mutantTested` per mutant as PIT hands over each class's
 * results, then the report-schema document, PIT's own score on stdout, and `runFinished`.
 */
public final class ControllerEventsListenerFactory implements MutationResultListenerFactory {
  @Override
  public MutationResultListener getListener(Properties props, ListenerArguments args) {
    ControllerRun run = ControllerRun.open(args.data());
    Map<String, List<String>> byFile = new TreeMap<>();
    List<DetectionStatus> statuses = new ArrayList<>();
    return new MutationResultListener() {
      @Override
      public void runStart() {}

      @Override
      public void handleMutationResult(ClassMutationResults results) {
        for (MutationResult r : results.getMutations()) {
          String path = run.path(r.getDetails());
          String mutant = run.mutant(r.getDetails(), Optional.of(r));
          byFile.computeIfAbsent(path, k -> new ArrayList<>()).add(mutant);
          statuses.add(r.getStatus());
          run.emit("{\"type\":\"mutantTested\",\"protocolVersion\":1,\"file\":" + Json.str(path)
              + ",\"mutant\":" + mutant + "}");
        }
      }

      @Override
      public void runEnd() {
        endRun(run, byFile, statuses);
      }
    };
  }

  /**
   * Writes the report and PIT's score, then emits `runFinished` only when no mutant is
   * NOT_STARTED (a STARTED mutant adds a `warning` first). A NOT_STARTED mutant means PIT stopped early; without `runFinished`
   * the controller keeps the event-built results and marks the run partial.
   */
  static void endRun(ControllerRun run, Map<String, List<String>> byFile,
      List<DetectionStatus> statuses) {
    try {
      Files.createDirectories(run.reportPath.toAbsolutePath().getParent());
      Map<String, List<String>> reported = new TreeMap<>();
      byFile.forEach((file, mutants) -> reported.put(file, new ArrayList<>(mutants)));
      run.ignoredMutants().forEach((file, mutants) ->
          reported.computeIfAbsent(file, k -> new ArrayList<>()).addAll(mutants));
      Files.writeString(run.reportPath, ReportDocument.json(run.workspaceRoot, reported, run::lines, run.testFiles()),
          StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    System.out.println(Statuses.pitScoreLine(statuses));
    String testFilesProblem = run.takeTestFilesProblem();
    if (testFilesProblem != null) {
      run.emit("{\"type\":\"warning\",\"protocolVersion\":1,\"message\":" + Json.str("pit: " + testFilesProblem) + "}");
    }
    for (String stale : run.staleWarnings()) {
      run.emit("{\"type\":\"warning\",\"protocolVersion\":1,\"message\":" + Json.str(stale) + "}");
    }
    if (!Statuses.allFinished(statuses)) return;
    if (Statuses.anyStarted(statuses)) {
      long started = statuses.stream().filter(s -> s == DetectionStatus.STARTED).count();
      run.emit("{\"type\":\"warning\",\"protocolVersion\":1,\"message\":"
          + Json.str(started + " mutant" + (started == 1 ? " was" : "s were")
              + " left STARTED by PIT (its minion exited cleanly) and is reported as RuntimeError"
              + "; the run is otherwise complete")
          + "}");
    }
    String partial = run.partialReason();
    run.emit("{\"type\":\"runFinished\",\"protocolVersion\":1,\"report\":"
        + Json.str(run.reportPath.toString().replace('\\', '/'))
        + (partial == null ? "" : ",\"partial\":true,\"partialReason\":" + Json.str(partial)) + "}");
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
