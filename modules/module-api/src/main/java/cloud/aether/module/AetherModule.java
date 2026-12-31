package cloud.aether.module;

/**
 * Entry point of a controller module.
 *
 * <p>A module is a jar with a {@code META-INF/aether-module.json} descriptor ({@link ModuleDescriptor}). It runs in its own
 * class loader in the active controller. Everything registered through the {@link ModuleContext} is removed automatically
 * when the module is disabled.
 *
 * <p>Lifecycle: the no-argument constructor runs when the module is found; {@link #onLoad} once after that;
 * {@link #onEnable} when an administrator enables it, when its configuration changes (after {@link #onDisable}), and at
 * each controller start while it is enabled.
 */
public interface AetherModule {
    /** Called once, also for disabled modules. Do not start work here. */
    default void onLoad(ModuleDescriptor descriptor) {
    }

    /** Validates the configuration, registers routes and starts work. An exception leaves the module disabled and is shown to the administrator. */
    void onEnable(ModuleContext context) throws Exception;

    /** Releases resources that were not registered through the context. */
    default void onDisable() {
    }
}
