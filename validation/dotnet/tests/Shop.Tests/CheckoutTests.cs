using Xunit;

namespace Shop.Tests;

public class CheckoutTests
{
    [Fact]
    public void RunReturnsAmountPlusOneAndAudits()
    {
        Audit.Entries.Clear();
        Assert.Equal(10, Checkout.Run(9));
        Assert.Equal(["checkout"], Audit.Entries);
    }
}
