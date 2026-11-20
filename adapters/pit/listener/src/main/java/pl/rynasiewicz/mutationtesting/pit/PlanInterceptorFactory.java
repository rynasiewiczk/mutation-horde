package pl.rynasiewicz.mutationtesting.pit;

import java.util.Collection;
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
        for (String warning : run.selectionWarnings(params.data().getMutationEngine())) {
          run.emit("{\"type\":\"warning\",\"protocolVersion\":1,\"message\":" + Json.str(warning) + "}");
        }
        Collection<MutationDetails> kept = all.stream().filter(run::keeps).collect(Collectors.toList());
        String note = run.takeUnmappedNote();
        if (note != null) System.err.println(note);
        String planned = kept.stream()
            .map(d -> "{\"file\":" + Json.str(run.path(d)) + ",\"mutant\":"
                + run.mutant(d, Optional.empty()) + "}")
            .collect(Collectors.joining(","));
        run.emit("{\"type\":\"planReady\",\"protocolVersion\":1,\"mutants\":[" + planned + "]}");
        return kept;
      }

      @Override
      public InterceptorType type() {
        return InterceptorType.REPORT;
      }
    };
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
