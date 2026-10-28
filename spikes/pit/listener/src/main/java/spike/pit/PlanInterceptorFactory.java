package spike.pit;

import java.nio.file.Path;
import java.util.Collection;
import java.util.stream.Collectors;
import org.pitest.mutationtest.build.InterceptorParameters;
import org.pitest.mutationtest.build.InterceptorType;
import org.pitest.mutationtest.build.ProjectMutationInterceptor;
import org.pitest.mutationtest.build.ProjectMutationInterceptorFactory;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.plugin.Feature;

/**
 * Spike: sees every mutant after filtering, in the main process, before any is tested,
 * and emits them as one planReady event. Drops mutants whose description matches the
 * excludeDescriptions property (PIT's avoidCallsTo works per line and drops real mutants too).
 */
public final class PlanInterceptorFactory implements ProjectMutationInterceptorFactory {
  @Override
  public ProjectMutationInterceptor createInterceptor(InterceptorParameters params) {
    Mutants.open(params.data());
    Path root = Path.of(params.data().getFreeFormProperties().getProperty("workspaceRoot", "."));
    Collection<Path> sourceDirs = params.data().getSourcePaths();
    return new ProjectMutationInterceptor() {
      @Override
      public Collection<MutationDetails> intercept(Collection<MutationDetails> all) {
        String exclude = params.data().getFreeFormProperties().getProperty("excludeDescriptions");
        Collection<MutationDetails> mutations = exclude == null ? all : all.stream()
            .filter(d -> !d.getDescription().matches(exclude))
            .collect(Collectors.toList());
        String planned = mutations.stream()
            .map(d -> {
              String path = Mutants.path(d, sourceDirs, root);
              return "{\"file\":" + Json.str(path) + ",\"mutant\":"
                  + Mutants.mutant(d, java.util.Optional.empty(), root, path) + "}";
            })
            .collect(Collectors.joining(","));
        Mutants.emit("{\"type\":\"planReady\",\"t\":" + System.currentTimeMillis()
            + ",\"mutants\":[" + planned + "]}");
        return mutations;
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
        .withDescription("Emit planReady for the mutation controller");
  }

  @Override
  public String description() {
    return "Mutation controller planReady events";
  }
}
