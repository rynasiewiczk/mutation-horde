using Xunit;

namespace Shop.Tests;

public class PricingTests
{
    [Fact]
    public void TotalSumsItems()
    {
        Assert.Equal(0, Pricing.Total(new List<int>()));
        Assert.Equal(5, Pricing.Total(new List<int> { 5 }));
        Assert.Equal(6, Pricing.Total(new List<int> { 1, 2, 3 }));
        Assert.Equal(0, Pricing.Total(new List<int> { -4, 4 }));
    }
}
