package cloud.aether.common.minecraft;

/** Server software AETHER can provision. */
public enum SoftwareType {
    PAPER(false),
    PURPUR(false),
    VELOCITY(true),
    /** A Paper-compatible server jar shipped by the group's templates as {@code server.jar}. */
    CUSTOM(false);

    private final boolean proxy;

    SoftwareType(boolean proxy) {
        this.proxy = proxy;
    }

    public boolean isProxy() {
        return proxy;
    }
}
