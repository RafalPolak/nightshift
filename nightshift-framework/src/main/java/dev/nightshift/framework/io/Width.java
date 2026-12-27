package dev.nightshift.framework.io;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Number of characters a record component takes up in a fixed-width file. */
@Target(ElementType.RECORD_COMPONENT)
@Retention(RetentionPolicy.RUNTIME)
public @interface Width {

    /** At least 1. Values are padded when written, and stripped when read. */
    int value();
}
