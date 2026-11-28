using Xunit;

namespace Shop.Tests;

public class DiscountTests
{
    [Fact]
    public void RateIs10WellAbove100And0WellBelow()
    {
        Assert.Equal(10, Discount.Rate(500));
        Assert.Equal(0, Discount.Rate(10));
    }
}
