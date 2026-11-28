package pl.rynasiewicz.mutationtesting.pit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.pitest.mutationtest.build.InterceptorParameters;
import org.pitest.mutationtest.build.InterceptorType;
import org.pitest.mutationtest.build.ProjectMutationInterceptor;
import org.pitest.mutationtest.build.ProjectMutationInterceptorFactory;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.plugin.Feature;

/**
 * Runs in PIT's main process on the final mutant list, before any mutant is tested: drops the
 * mutants outside `target` or matching `excludeDescriptions`, and emits the rest as `planReady`.
 * Excluding by description, not PIT's `avoidCallsTo`, because `avoidCallsTo` drops every mutant on
 * a line that makes the call, real ones included.
 */
public final class PlanInterceptorFactory implements ProjectMutationInterceptorFactory {
  @Override
  public ProjectMutationInterceptor createInterceptor(InterceptorParameters params) {
    ControllerRun run = ControllerRun.open(params.data());
    return new ProjectMutationInterceptor() {
      @Override
      public Collection<MutationDetails> intercept(Collection<MutationDetails> all) {
        return plan(run, all, params.data().getMutationEngine());
      }

      @Override
      public InterceptorType type() {
        return InterceptorType.REPORT;
      }
    };
  }

  /**
   * The mutants PIT should test. Mutants outside the run are dropped silently; every other mutant
   * is in `planReady`, and those an ignore rule covers are not tested but reported as Ignored with
   * `<reason> (ignored by <source>)`, as a `mutantTested` event and in the final report.
   */
  static Collection<MutationDetails> plan(ControllerRun run, Collection<MutationDetails> all,
      String mutationEngine) {
    for (String warning : run.selectionWarnings(mutationEngine)) warn(run, warning);
    for (String warning : run.ignoreWarnings()) warn(run, warning);
    if (run.unionMissing() && ControllerEngineFactory.NAME.equals(mutationEngine)) {
      warn(run, "pit: the mutator list was not widened for ignore rules; a rule naming a mutator the"
          + " selection excludes may be reported stale");
    }
    // Every in-scope mutant is matched against the ignores, so a rule is judged on the full list;
    // changed lines and mutator selection then narrow what is planned and tested.
    List<MutationDetails> inScope = all.stream().filter(run::inScope).collect(Collectors.toList());
    Map<MutationDetails, Ignore> verdicts = new IdentityHashMap<>();
    for (MutationDetails d : inScope) verdicts.put(d, run.ignoredBy(d));
    Collection<MutationDetails> kept = inScope.stream().filter(run::selected).collect(Collectors.toList());
    String note = run.takeUnmappedNote();
    if (note != null) System.err.println(note);
    String planned = kept.stream()
        .map(d -> "{\"file\":" + Json.str(run.path(d)) + ",\"mutant\":"
            + run.mutant(d, Optional.empty()) + "}")
        .collect(Collectors.joining(","));
    run.emit("{\"type\":\"planReady\",\"protocolVersion\":1,\"mutants\":[" + planned + "]}");
    List<MutationDetails> toTest = new ArrayList<>();
    for (MutationDetails d : kept) {
      Ignore ignore = verdicts.get(d);
      if (ignore == null || run.audit()) {
        toTest.add(d);
        continue;
      }
      run.emit("{\"type\":\"mutantTested\",\"protocolVersion\":1,\"file\":" + Json.str(run.path(d))
          + ",\"mutant\":" + run.recordIgnored(d, ignore) + "}");
    }
    for (String warning : run.takeMarkerWarnings()) warn(run, warning);
    return toTest;
  }

  private static void warn(ControllerRun run, String message) {
    run.emit("{\"type\":\"warning\",\"protocolVersion\":1,\"message\":" + Json.str(message) + "}");
  }

  @Override
  public Feature provides() {
    return Feature.named("CONTROLLER_PLAN").withOnByDefault(true)
        .withDescription("Mutation controller: target filter, description excludes, planReady");
  }

  @Override
  public String description() {
    return "Mutation controller planReady events";
  }
}
