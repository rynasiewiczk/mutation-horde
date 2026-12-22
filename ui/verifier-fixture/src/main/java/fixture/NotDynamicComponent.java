package fixture;

/** Registered as an application component (non-dynamic); references a class the zip does not contain. */
public final class NotDynamicComponent {
    public NotDynamicComponent() {
        Missing.touch();
    }
}
