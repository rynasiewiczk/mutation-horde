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

  /** The ignore covering a mutant tested in an Audit run: its [source] for reasons, its [id] (`auditIgnore`), and whether the tests were [narrowed]. */
  static final class Audit {
    private final String source;
    private final String id;
    private final boolean narrowed;

    Audit(String source, String id, boolean narrowed) {
      this.source = source;
      this.id = id;
      this.narrowed = narrowed;
    }

    String source() {
      return source;
    }

    String id() {
      return id;
    }

    boolean narrowed() {
      return narrowed;
    }
  }

  /**
   * The statusReason of a mutant an ignore covers that was tested in an audit run: whether the
   * ignore is still needed, for the statuses that say so; null for the others, which keep their
   * own reason. A Timeout is detected for the score but too weak to delete an ignore on (ADR 0001).
   */
  static String auditReason(String reportStatus, String ignoreSource, boolean narrowed) {
    switch (reportStatus) {
      case "Killed": return "ignore " + ignoreSource + " no longer needed";
      case "Timeout": return "ignore " + ignoreSource + " (timed out, not proven)";
      case "Survived": return narrowed
          ? "ignore " + ignoreSource + " not proven needed (narrowed tests)"
          : "ignore " + ignoreSource + " still needed";
      case "NoCoverage": return "ignore " + ignoreSource + " not reached by the selected tests";
      default: return null;
    }
  }

  /** The `auditVerdict` of a tested mutant an ignore covers (ADR 0001 "Verdict per status"). */
  static String auditVerdict(String reportStatus, boolean narrowed) {
    switch (reportStatus) {
      case "Killed": return "noLongerNeeded";
      case "Survived": return narrowed ? "inconclusive" : "stillNeeded";
      case "NoCoverage": return "uncovered";
      default: return "inconclusive";
    }
  }

  /** The same, with [audit] naming the ignore that covers the mutant in an audit run, or null. */
  static String json(MutationDetails d, Optional<MutationResult> result, List<String> source,
      Supplier<Smap> smap, Audit audit) {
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
    String audited = audit == null ? null : auditReason(reportStatus, audit.source(), audit.narrowed());
    if (audited != null) {
      b.append(",\"statusReason\":").append(Json.str(audited));
    } else if (r.getStatus() == DetectionStatus.EQUIVALENT) {
      b.append(",\"statusReason\":\"equivalent\"");
    } else if (r.getKillingTest().isPresent()) {
      b.append(",\"statusReason\":").append(Json.str(r.getKillingTest().get()));
    }
    if (audit != null) {
      b.append(",\"auditVerdict\":").append(Json.str(auditVerdict(reportStatus, audit.narrowed())));
      b.append(",\"auditIgnore\":").append(Json.str(audit.id()));
    }
    b.append(",\"testsCompleted\":").append(r.getNumberOfTestsRun());
    b.append(",\"killedBy\":").append(Json.strs(r.getKillingTests()));
    b.append(",\"coveredBy\":").append(Json.strs(r.getCoveringTests()));
    return b.append("}").toString();
  }
}
