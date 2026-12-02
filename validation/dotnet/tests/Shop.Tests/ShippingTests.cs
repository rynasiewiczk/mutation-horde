using Xunit;

namespace Shop.Tests;

public class ShippingTests
{
    [Fact]
    public void FeeIsWaivedFromTheThreshold()
    {
        Assert.Equal(49, Shipping.Fee(0));
        Assert.Equal(49, Shipping.Fee(499));
        Assert.Equal(0, Shipping.Fee(500));
        Assert.Equal(0, Shipping.Fee(900));
    }
}
