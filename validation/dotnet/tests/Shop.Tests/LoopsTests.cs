using Xunit;

namespace Shop.Tests;

public class LoopsTests
{
    [Fact]
    public void SpinSums0ToNMinus1()
    {
        Assert.Equal(10, Loops.Spin(5));
        Assert.Equal(0, Loops.Spin(0));
    }
}
