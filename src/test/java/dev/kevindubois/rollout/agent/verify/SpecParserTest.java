package dev.kevindubois.rollout.agent.verify;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpecParserTest {

    private static final String FULL_SPEC_YAML = """
            apiVersion: dark-factory.io/v1alpha1
            name: dark-factory-dashboard
            functionalChecks:
              - name: storefront_home
                method: get
                path: /
                expectedStatus: 200
                bodyContains: "Sign up"
              - name: health_ready
                path: /q/health/ready
            slos:
              - name: signup_conversion
                metric: signup_conversion_rate
                operator: ">="
                threshold: 0.30
                minSamples: 30
              - name: error_rate
                metric: http_error_rate
                operator: "<="
                threshold: 0.05
                minSamples: 50
            experiment:
              name: streamlined-signup-v2
              hypothesis: "Single-step signup lifts conversion by at least 5pp"
              metric: signup_conversion_rate
              baselineVariant: control
              candidateVariant: streamlined
              minLift: 0.05
              minSamples: 200
              duration: 15m
            """;

    @Test
    void parsesFullSpecWithFunctionalChecksSlosAndExperiment() {
        DarkFactorySpec spec = SpecParser.parse(FULL_SPEC_YAML);

        assertThat(spec.apiVersion()).isEqualTo("dark-factory.io/v1alpha1");
        assertThat(spec.name()).isEqualTo("dark-factory-dashboard");

        assertThat(spec.functionalChecks()).hasSize(2);
        DarkFactorySpec.FunctionalCheck firstCheck = spec.functionalChecks().get(0);
        assertThat(firstCheck.name()).isEqualTo("storefront_home");
        assertThat(firstCheck.method()).isEqualTo("GET");
        assertThat(firstCheck.path()).isEqualTo("/");
        assertThat(firstCheck.expectedStatus()).isEqualTo(200);
        assertThat(firstCheck.bodyContains()).isEqualTo("Sign up");

        // Omitted method and expectedStatus fall back to GET / 200
        DarkFactorySpec.FunctionalCheck secondCheck = spec.functionalChecks().get(1);
        assertThat(secondCheck.method()).isEqualTo("GET");
        assertThat(secondCheck.expectedStatus()).isEqualTo(200);

        assertThat(spec.slos()).hasSize(2);
        assertThat(spec.slos().get(0).metric()).isEqualTo("signup_conversion_rate");
        assertThat(spec.slos().get(0).operator()).isEqualTo(">=");
        assertThat(spec.slos().get(0).threshold()).isEqualTo(0.30);
        assertThat(spec.slos().get(0).minSamples()).isEqualTo(30);

        assertThat(spec.experiment()).isNotNull();
        assertThat(spec.experiment().name()).isEqualTo("streamlined-signup-v2");
        assertThat(spec.experiment().baselineVariant()).isEqualTo("control");
        assertThat(spec.experiment().candidateVariant()).isEqualTo("streamlined");
        assertThat(spec.experiment().minLift()).isEqualTo(0.05);
        assertThat(spec.experiment().minSamples()).isEqualTo(200);
        assertThat(spec.experiment().duration()).isEqualTo("15m");
    }

    @Test
    void promptSummaryIncludesChecksSlosAndExperiment() {
        DarkFactorySpec spec = SpecParser.parse(FULL_SPEC_YAML);

        String summary = spec.toPromptSummary();

        assertThat(summary)
                .contains("DARK FACTORY SPEC (name=dark-factory-dashboard, apiVersion=dark-factory.io/v1alpha1)")
                .contains("storefront_home: GET / -> HTTP 200 (body contains 'Sign up')")
                .contains("health_ready: GET /q/health/ready -> HTTP 200")
                .contains("signup_conversion: signup_conversion_rate >= 0.3 (minSamples=30)")
                .contains("error_rate: http_error_rate <= 0.05 (minSamples=50)")
                .contains("streamlined-signup-v2 (control vs streamlined, metric=signup_conversion_rate, minLift=0.05, minSamples=200, duration=15m)")
                .contains("Single-step signup lifts conversion by at least 5pp");
    }

    @Test
    void ignoresUnknownFieldsForForwardCompatibility() {
        String yamlWithExtra = """
                apiVersion: dark-factory.io/v1alpha1
                name: preview-app
                futureField: ignored-value
                slos:
                  - name: conversion
                    metric: signup_conversion_rate
                    operator: ">="
                    threshold: 0.35
                    minSamples: 40
                """;

        DarkFactorySpec spec = SpecParser.parse(yamlWithExtra);
        assertThat(spec.name()).isEqualTo("preview-app");
        assertThat(spec.slos()).hasSize(1);
    }

    @Test
    void rejectsMalformedOrEmptyYaml() {
        assertThatThrownBy(() -> SpecParser.parse(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SpecParser.parse("   "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SpecParser.parse("slos:\n  - [unclosed"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid dark-factory spec YAML");
        assertThatThrownBy(() -> SpecParser.parse("unrelated: value"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidSloOperatorAndMissingCheckPath() {
        String badOperator = """
                name: broken-slo
                slos:
                  - name: conversion
                    metric: signup_conversion_rate
                    operator: "~="
                    threshold: 0.30
                """;
        assertThatThrownBy(() -> SpecParser.parse(badOperator))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported SLO operator");

        String missingPath = """
                name: broken-check
                functionalChecks:
                  - name: home
                    method: GET
                """;
        assertThatThrownBy(() -> SpecParser.parse(missingPath))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("non-blank path");
    }

    @Test
    void parseOrDefaultFallsBackWhenBlankAndRejectsInvalidNonBlankYaml() {
        DarkFactorySpec fallback = SpecParser.parseOrDefault(null);
        assertThat(fallback.slos()).hasSize(1);
        assertThat(fallback.slos().get(0).metric()).isEqualTo("signup_conversion_rate");

        assertThatThrownBy(() -> SpecParser.parseOrDefault("slos: [unclosed"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
