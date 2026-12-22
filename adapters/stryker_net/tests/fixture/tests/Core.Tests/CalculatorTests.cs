using Core;
using Xunit;

namespace Core.Tests;

public class CalculatorTests
{
    [Fact] public void Add_sums() => Assert.Equal(5, Calculator.Add(2, 3));
    [Fact] public void IsPositive_true_for_one() => Assert.True(Calculator.IsPositive(1));
    [Fact] public void IsPositive_false_for_minus_one() => Assert.False(Calculator.IsPositive(-1));
    [Fact] public void Clamp_caps() => Assert.Equal(3, Calculator.Clamp(10, 3));
}

public class OtherTests
{
    [Fact] public void Greets() => Assert.Equal("Hello Ann", Multi.Greeter.Greet("Ann"));
    [Fact] public void Subtracts() => Assert.Equal(1, Odd.Zdzblo.Sub(3, 2));
}
