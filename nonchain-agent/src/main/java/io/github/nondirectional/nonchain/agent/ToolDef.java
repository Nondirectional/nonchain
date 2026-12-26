package io.github.nondirectional.nonchain.agent;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** A public instance method with one record argument and, optionally, a ToolContext. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ToolDef {
    String name();
    String description();

    /** Set together with targets to restrict one required string field. */
    String targetField() default "";

    String[] targets() default {};
}
