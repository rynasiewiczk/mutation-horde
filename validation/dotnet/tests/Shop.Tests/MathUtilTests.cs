using Xunit;

namespace Shop.Tests;

public class MathUtilTests
{
    [Fact]
    public void Abs()
    {
        Assert.Equal(3, MathUtil.Abs(-3));
        Assert.Equal(3, MathUtil.Abs(3));
        Assert.Equal(0, MathUtil.Abs(0));
    }
}
