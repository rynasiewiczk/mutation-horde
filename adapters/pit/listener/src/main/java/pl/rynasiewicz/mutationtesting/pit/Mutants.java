package pl.rynasiewicz.mutationtesting.pit;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.pitest.mutationtest.DetectionStatus;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

/** PIT mutants as report-schema `MutantResult` JSON. */
final class Mutants {
  private Mutants() {}

  /** Stable across runs on unchanged code: class, method, descriptor, instruction indexes, mutator. */
  static String id(MutationIdentifier id) {
    String indexes = id.getIndexes().stream().map(String::valueOf).collect(Collectors.joining("_"));
    return id.getClassName().asJavaName() + "#" + id.getLocation().getMethodName()
        + id.getLocation().getMethodDesc() + "@" + indexes + ":" + simpleName(id.getMutator());
  }

  private static String simpleName(String mutator) {
    return mutator.substring(mutator.lastIndexOf('.') + 1);
  }

  /** A mutant dropped by an ignore rule: reported as Ignored with [statusReason], never tested. */
  static String ignored(MutationDetails d, String statusReason, List<String> source, Supplier<Smap> smap) {
    String pending = json(d, Optional.empty(), source, smap);
    String tail = ",\"status\":\"Pending\"}";
    return pending.substring(0, pending.length() - tail.length())
        + ",\"status\":\"Ignored\",\"statusReason\":" + Json.str(statusReason) + "}";
  }

  /**
   * PIT reports no columns, so the location is the whole line, from column 1 to one past its last
   * character. A line past the end of the file is mapped back through the class's SMAP; PIT's own
   * line stays in `pit.line`.
   */
  static String json(MutationDetails d, Optional<MutationResult> result, List<String> source,
      Supplier<Smap> smap) {
    int pitLine = d.getLineNumber();
    int line = pitLine > source.size() ? smap.get().callSite(pitLine) : pitLine;
    int endColumn = line >= 1 && line <= source.size() ? source.get(line - 1).length() + 1 : 2;
    StringBuilder b = new StringBuilder("{");
    b.append("\"id\":").append(Json.str(id(d.getId())));
    b.append(",\"mutatorName\":").append(Json.str(simpleName(d.getMutator())));
    b.append(",\"description\":").append(Json.str(d.getDescription()));
    b.append(",\"location\":{\"start\":{\"line\":").append(line).append(",\"column\":1}")
        .append(",\"end\":{\"line\":").append(line).append(",\"column\":").append(endColumn)
        .append("}}");
    b.append(",\"pit\":{\"line\":").append(pitLine)
        .append(",\"class\":").append(Json.str(d.getClassName().asJavaName()))
        .append(",\"method\":").append(Json.str(d.getMethod()));
    result.ifPresent(r -> b.append(",\"status\":").append(Json.str(r.getStatus().name())));
    b.append("}");
    if (result.isEmpty()) {
      return b.append(",\"status\":\"Pending\"}").toString();
    }
    MutationResult r = result.get();
    b.append(",\"status\":").append(Json.str(Statuses.reportStatus(r.getStatus())));
    if (r.getStatus() == DetectionStatus.EQUIVALENT) {
      b.append(",\"statusReason\":\"equivalent\"");
    } else if (r.getKillingTest().isPresent()) {
      b.append(",\"statusReason\":").append(Json.str(r.getKillingTest().get()));
    }
    b.append(",\"testsCompleted\":").append(r.getNumberOfTestsRun());
    b.append(",\"killedBy\":").append(Json.strs(r.getKillingTests()));
    b.append(",\"coveredBy\":").append(Json.strs(r.getCoveringTests()));
    return b.append("}").toString();
  }
}
