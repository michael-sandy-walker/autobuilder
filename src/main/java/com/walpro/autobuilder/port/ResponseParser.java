package com.walpro.autobuilder.port;

/** T4-MI: reads a role's answer, as the model wrote it, into the role's outcome. */
public interface ResponseParser<T> {

    T parse(String content);
}
