package pl.rynasiewicz.mutationtesting.pit;

import java.util.Map;
import org.pitest.mutationtest.EngineArguments;
import org.pitest.mutationtest.MutationEngineFactory;
import org.pitest.mutationtest.engine.MutationEngine;
import org.pitest.mutationtest.engine.gregor.config.GregorEngineFactory;

/**
 * PIT's own Gregor engine with the workspace's mutator selection (`MUTATION_MUTATORS`) applied to
 * its `mutators` list, so an excluded mutator is never generated. Selected with
 * `mutationEngine = "controller"` in the build. PIT builds the engine in the main process and in
 * every minion; the variable is inherited, so all of them agree.
 */
public final class ControllerEngineFactory implements MutationEngineFactory {
  static final String NAME = "controller";

  @Override
  public MutationEngine createEngine(EngineArguments arguments) {
    return createEngine(arguments, System.getenv());
  }

  MutationEngine createEngine(EngineArguments arguments, Map<String, String> env) {
    MutatorSelection selection = MutatorSelection.fromEnv(env);
    EngineArguments effective = selection == null ? arguments
        : arguments.withMutators(selection.mutators(arguments.mutators()));
    return new GregorEngineFactory().createEngine(effective);
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String description() {
    return "Gregor engine restricted to the mutation controller's mutator selection";
  }
}
