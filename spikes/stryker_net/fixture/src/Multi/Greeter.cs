namespace Multi;

public static class Greeter
{
    public static string Greet(string name) => name.Length == 0 ? "Hello" : "Hello " + name;
}
