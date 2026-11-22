using Xunit;

namespace Shop.Tests;

public class ConstantsTests
{
    [Fact]
    public void Value()
    {
        Assert.Equal(42, Constants.Value);
    }
}
