using Lib;
using Xunit;

namespace Lib.Tests;

public class ATests
{
    [Fact] public void Big_at_threshold() => Assert.True(A.IsBig(10));
    [Fact] public void Not_big_at_zero() => Assert.False(A.IsBig(0));
    [Fact] public void Doubles() => Assert.Equal(6, A.Double(3));
}
