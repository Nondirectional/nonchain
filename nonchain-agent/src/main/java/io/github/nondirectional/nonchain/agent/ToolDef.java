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

    /** Record the outcome of an external operation independently of the model-visible result. */
    boolean sideEffects() default false;

    /** Require a separate decision from the runtime's approval handler for every call. */
    boolean approvalRequired() default false;

    /** Set together with targets to restrict one required string field. */
    String targetField() default "";

    String[] targets() default {};
}
