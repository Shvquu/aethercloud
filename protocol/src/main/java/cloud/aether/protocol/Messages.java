package cloud.aether.protocol;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Names of message types. Every message record declares its wire name with {@link Name}. */
public final class Messages {
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Name {
        String value();
    }

    private static final ClassValue<String> NAMES = new ClassValue<>() {
        @Override
        protected String computeValue(Class<?> type) {
            var name = type.getAnnotation(Name.class);
            if (name == null) {
                throw new IllegalArgumentException(type + " has no @Messages.Name");
            }
            return name.value();
        }
    };

    private Messages() {
    }

    public static String nameOf(Class<?> type) {
        return NAMES.get(type);
    }
}
