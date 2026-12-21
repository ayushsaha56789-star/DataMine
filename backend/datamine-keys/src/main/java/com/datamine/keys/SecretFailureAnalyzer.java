package com.datamine.keys;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Prints a {@link SecretException} as Spring Boot's start-failure report instead of a stack trace. It needs no
 * constructor arguments: secrets are resolved before the application context exists, and Spring Boot then loads only
 * the analyzers it can make without one.
 */
public class SecretFailureAnalyzer extends AbstractFailureAnalyzer<SecretException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, SecretException cause) {
        return new FailureAnalysis(cause.getMessage(), cause.getAction(), cause);
    }
}
