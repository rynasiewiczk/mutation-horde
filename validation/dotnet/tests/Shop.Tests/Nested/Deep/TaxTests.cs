using Shop.Nested.Deep;
using Xunit;

namespace Shop.Tests.Nested.Deep;

public class TaxTests
{
    [Fact]
    public void RateIs25Percent()
    {
        Assert.Equal(50, Tax.Rate(200));
        Assert.Equal(0, Tax.Rate(0));
    }
}
