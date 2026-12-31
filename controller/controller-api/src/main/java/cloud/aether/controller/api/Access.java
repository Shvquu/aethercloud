package cloud.aether.controller.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks endpoints that are open to {@link Level#ANYONE} or to {@link Level#SIGNED_IN} callers without a special permission. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@interface Access {
    enum Level {
        ANYONE,
        SIGNED_IN
    }

    Level value();

    /** Whether a standby controller answers too. */
    boolean standby() default false;
}
