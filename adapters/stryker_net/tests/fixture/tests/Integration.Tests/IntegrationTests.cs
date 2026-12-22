using Core;
using Xunit;

namespace Integration.Tests;

public class IntegrationTests
{
    [Fact] public void Clamp_passes_small_values() => Assert.Equal(1, Calculator.Clamp(1, 3));
    [Fact] public void Twice() => Assert.Equal(4, Shared.Linked.Twice(2));
}
