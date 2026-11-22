namespace Shop.Nested.Deep;

public static class Tax
{
    public static int Rate(int amount)
    {
        return amount * 25 / 100;
    }
}
