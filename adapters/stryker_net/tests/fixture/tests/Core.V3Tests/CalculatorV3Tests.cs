using Core;
using Xunit;

namespace Core.V3Tests;

public class CalculatorV3Tests
{
    [Fact] public void Add_sums() => Assert.Equal(7, Calculator.Add(3, 4));
}
