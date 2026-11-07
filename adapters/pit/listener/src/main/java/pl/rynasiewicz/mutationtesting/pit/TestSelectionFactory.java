package pl.rynasiewicz.mutationtesting.pit;

import java.util.function.Supplier;
import org.pitest.mutationtest.build.TestFilter;
import org.pitest.mutationtest.build.TestFilterFactory;
import org.pitest.mutationtest.build.TestFilterParams;
import org.pitest.plugin.Feature;

/**
 * Narrows the tests PIT runs against each mutant to the controller's `tests` property (the
 * related test files), so the adapter can claim `testSelection`. PIT builds its test filters
 * before the mutation interceptors, so the run is looked up when a test is first checked, by which
 * time the plan interceptor has opened it; with no open run, or empty `tests`, every test is kept.
 */
public final class TestSelectionFactory implements TestFilterFactory {
  @Override
  public TestFilter makeFilter(TestFilterParams params) {
    return filter(ControllerRun::current);
  }

  static TestFilter filter(Supplier<ControllerRun> run) {
    return (test, mutant) -> {
      ControllerRun current = run.get();
      return current == null || current.runsTest(test);
    };
  }

  @Override
  public Feature provides() {
    return Feature.named("CONTROLLER_TESTS").withOnByDefault(true)
        .withDescription("Mutation controller: run only the related tests named in `tests`");
  }

  @Override
  public String description() {
    return "Mutation controller test selection";
  }
}
