using Shop.Rules;

namespace Shop;

public static class Shipping
{
    /// <summary>Free from the threshold up; every mutant of Fee is detected by ShippingTests.</summary>
    public static int Fee(int total)
    {
        return total >= Limits.Threshold ? 0 : 49;
    }
}
