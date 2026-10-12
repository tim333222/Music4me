package org.junit.jupiter.api

/** LOCAL SHIM ONLY: stands in for JUnit 5 where Maven Central is unreachable. Not part of the Gradle build. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Test
