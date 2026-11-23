using Xunit;

namespace Shop.Tests;

public class CodesTests
{
    [Fact]
    public void LabelNamesEachCode()
    {
        Assert.Equal("none", Codes.Label(""));
        Assert.Equal("fine", Codes.Label("ok"));
        Assert.Equal("other", Codes.Label("x"));
    }
}
