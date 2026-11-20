using Lib;
using Xunit;

namespace Lib.Tests;

public class BTests
{
    [Fact] public void Adds() => Assert.Equal(5, B.Add(2, 3));
    [Fact] public void Clamp_caps() => Assert.Equal(3, B.Clamp(10, 3));
}
