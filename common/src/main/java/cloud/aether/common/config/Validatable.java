package cloud.aether.common.config;

import java.util.function.Consumer;

/** Configuration objects report every problem at once instead of failing on the first. */
public interface Validatable {
    void validate(Consumer<String> problems);
}
