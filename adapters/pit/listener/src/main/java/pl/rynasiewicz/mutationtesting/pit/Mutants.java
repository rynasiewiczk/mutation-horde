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
    return json(d, result, source, smap, null);
  }

  /**
   * The statusReason of a mutant an ignore covers that was tested in an audit run: whether the
   * ignore is still needed, for the statuses that say so; null for the others, which keep their
   * own reason. A Timeout counts as detected, marked in the wording only.
   */
  static String auditReason(String reportStatus, String ignoreSource) {
    switch (reportStatus) {
      case "Killed": return "ignore " + ignoreSource + " no longer needed";
      case "Timeout": return "ignore " + ignoreSource + " (timed out) no longer needed";
      case "Survived":
      case "NoCoverage": return "ignore " + ignoreSource + " still needed";
      default: return null;
    }
  }

  /** The same, with [auditSource] naming the ignore that covers the mutant in an audit run, or null. */
  static String json(MutationDetails d, Optional<MutationResult> result, List<String> source,
      Supplier<Smap> smap, String auditSource) {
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
    String reportStatus = Statuses.reportStatus(r.getStatus());
    b.append(",\"status\":").append(Json.str(reportStatus));
    String audited = auditSource == null ? null : auditReason(reportStatus, auditSource);
    if (audited != null) {
      b.append(",\"statusReason\":").append(Json.str(audited));
    } else if (r.getStatus() == DetectionStatus.EQUIVALENT) {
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
