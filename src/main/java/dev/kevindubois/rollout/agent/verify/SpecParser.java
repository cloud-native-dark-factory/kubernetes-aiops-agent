package dev.kevindubois.rollout.agent.verify;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.util.Set;

/**
 * Parses {@code dark-factory-spec.yaml} documents into {@link DarkFactorySpec}
 * records using Jackson's YAML mapper.
 */
public final class SpecParser {

    private static final Set<String> VALID_OPERATORS = Set.of(">=", "<=", ">", "<", "==");

    private static final YAMLMapper YAML_MAPPER = YAMLMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    private SpecParser() {
    }

    /**
     * Parses a YAML string into a validated {@link DarkFactorySpec}.
     *
     * @throws IllegalArgumentException if the YAML is blank, syntactically invalid,
     *                                  or does not represent a valid dark-factory spec
     */
    public static DarkFactorySpec parse(String yaml) {
        if (yaml == null || yaml.isBlank()) {
            throw new IllegalArgumentException("Spec YAML must not be blank");
        }
        DarkFactorySpec spec;
        try {
            spec = YAML_MAPPER.readValue(yaml, DarkFactorySpec.class);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Invalid dark-factory spec YAML: " + e.getOriginalMessage(), e);
        }
        if (spec == null) {
            throw new IllegalArgumentException("Spec YAML did not contain a dark-factory spec document");
        }
        validate(spec);
        return spec;
    }

    /**
     * Parses {@code yaml} when present, or falls back to {@link DarkFactorySpec#defaultSpec()}
     * when {@code yaml} is null or blank.
     *
     * @throws IllegalArgumentException if non-blank YAML is invalid
     */
    public static DarkFactorySpec parseOrDefault(String yaml) {
        if (yaml == null || yaml.isBlank()) {
            return DarkFactorySpec.defaultSpec();
        }
        return parse(yaml);
    }

    private static void validate(DarkFactorySpec spec) {
        boolean hasIdentity = (spec.name() != null && !spec.name().isBlank())
                || (spec.apiVersion() != null && !spec.apiVersion().isBlank());
        boolean hasRules = !spec.functionalChecks().isEmpty()
                || !spec.slos().isEmpty()
                || spec.experiment() != null;
        if (!hasIdentity && !hasRules) {
            throw new IllegalArgumentException(
                    "Spec YAML must declare at least a name, functionalChecks, slos, or experiment");
        }

        for (DarkFactorySpec.FunctionalCheck check : spec.functionalChecks()) {
            if (check == null || check.path() == null || check.path().isBlank()) {
                throw new IllegalArgumentException("Each functional check must declare a non-blank path");
            }
        }

        for (DarkFactorySpec.Slo slo : spec.slos()) {
            if (slo == null || slo.metric() == null || slo.metric().isBlank()) {
                throw new IllegalArgumentException("Each SLO must declare a non-blank metric");
            }
            if (!VALID_OPERATORS.contains(slo.operator())) {
                throw new IllegalArgumentException(
                        "Unsupported SLO operator '" + slo.operator() + "' for metric " + slo.metric());
            }
        }
    }
}
