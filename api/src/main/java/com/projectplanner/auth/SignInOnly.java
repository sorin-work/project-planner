package com.projectplanner.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * For an endpoint that is about the account itself: how it is signed in to, and what can sign
 * in to it. A personal API token cannot reach it, a read and write one neither, so that a token
 * that leaked cannot be turned into the whole account. On a method, or on the class for all of
 * its methods. {@link ApiTokenFilter} refuses the request, and the API reference says so by
 * itself.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface SignInOnly {
}
