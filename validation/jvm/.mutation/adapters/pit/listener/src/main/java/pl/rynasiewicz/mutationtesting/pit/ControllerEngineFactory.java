package pl.rynasiewicz.mutationtesting.pit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.pitest.classinfo.ClassByteArraySource;
import org.pitest.mutationtest.EngineArguments;
import org.pitest.mutationtest.MutationEngineFactory;
import org.pitest.mutationtest.engine.Mutater;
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
    return new UnionEngine(effective);
  }

  /**
   * The engine of this process. In the main process, once the plan interceptor has opened the run,
   * it also generates the mutators that ignore rules and inline markers name beyond the selection
   * (PIT builds the engine before the plan interceptor, so the choice waits for the first
   * mutator request); the extras are dropped before testing. A minion has no run and builds the
   * plain selection, which resolves every mutant the main process kept.
   */
  private static final class UnionEngine implements MutationEngine {
    private final EngineArguments effective;
    private final MutationEngine plain;
    private MutationEngine chosen;

    UnionEngine(EngineArguments effective) {
      this.effective = effective;
      this.plain = new GregorEngineFactory().createEngine(effective);
    }

    @Override
    public Mutater createMutator(ClassByteArraySource source) {
      return engine().createMutator(source);
    }

    @Override
    public Collection<String> getMutatorNames() {
      return plain.getMutatorNames();
    }

    @Override
    public String getName() {
      return plain.getName();
    }

    private synchronized MutationEngine engine() {
      if (chosen == null) {
        chosen = plain;
        ControllerRun run = ControllerRun.current();
        if (run != null) {
          List<String> extras = run.unionExtras(effective.mutators());
          if (!extras.isEmpty()) {
            chosen = new GregorEngineFactory().createEngine(
                effective.withMutators(withExtras(effective.mutators(), extras)));
          }
        }
      }
      return chosen;
    }
  }

  /** [mutators] with each extra id added, and an exclusion of an extra id lifted. */
  static List<String> withExtras(Collection<String> mutators, List<String> extras) {
    List<String> out = new ArrayList<>();
    for (String name : mutators) {
      String trimmed = name.trim();
      boolean lifted = trimmed.startsWith("-") && extras.stream().anyMatch(e -> e.equalsIgnoreCase(trimmed.substring(1)));
      if (!lifted) out.add(name);
    }
    if (mutators.stream().allMatch(n -> n.trim().startsWith("-"))) out.add("DEFAULTS");
    out.addAll(extras);
    return out;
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
