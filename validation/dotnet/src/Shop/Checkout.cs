namespace Shop;

public static class Checkout
{
    public static int Run(int amount)
    {
        Audit.Log("checkout");
        return amount + 1;
    }
}
