package dev.kevindubois.rollout.agent.verify;

import org.snakeyaml.engine.v2.api.LoadSettings;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLFactory;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * Parses {@code dark-factory-spec.yaml} documents into validated
 * {@link DarkFactorySpec} records using a hardened Jackson YAML mapper with
 * size limits and alias-expansion disabled.
 */
public final class SpecParser {

    /** Maximum permitted {@code specYaml} payload size in UTF-8 bytes (32 KiB). */
    public static final int MAX_YAML_BYTES = 32 * 1024;

    /** Maximum number of functional checks accepted in one spec. */
    public static final int MAX_CHECKS = 25;

    /** Maximum number of business SLOs accepted in one spec. */
    public static final int MAX_SLOS = 25;

    /** Upper bound on {@code minSamples} to reject unreasonable inputs. */
    public static final int MAX_MIN_SAMPLES = 100_000;

    private static final Set<String> VALID_OPERATORS = Set.of(">=", "<=", ">", "<", "==");
    private static final Set<String> VALID_HTTP_METHODS = Set.of(
            "GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");

    private static final YAMLMapper YAML_MAPPER = buildMapper();

    private SpecParser() {
    }

    private static YAMLMapper buildMapper() {
        LoadSettings loadSettings = LoadSettings.builder()
                .setMaxAliasesForCollections(0)
                .setAllowRecursiveKeys(false)
                .setAllowDuplicateKeys(false)
                .setCodePointLimit(MAX_YAML_BYTES)
                .build();
        YAMLFactory factory = YAMLFactory.builder()
                .loadSettings(loadSettings)
                .build();
        return YAMLMapper.builder(factory)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .build();
    }

    /**
     * Parses a YAML string into a validated {@link DarkFactorySpec}.
     *
     * @throws IllegalArgumentException if the YAML is blank, exceeds size limits,
     *                                  is syntactically invalid, or fails spec validation
     */
    public static DarkFactorySpec parse(String yaml) {
        if (yaml == null || yaml.isBlank()) {
            throw new IllegalArgumentException("Spec YAML must not be blank");
        }
        if (yaml.getBytes(StandardCharsets.UTF_8).length > MAX_YAML_BYTES) {
            throw new IllegalArgumentException("Spec YAML exceeds maximum size of " + MAX_YAML_BYTES + " bytes");
        }
        DarkFactorySpec spec;
        try {
            spec = YAML_MAPPER.readValue(yaml, DarkFactorySpec.class);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid dark-factory spec YAML", e);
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
        boolean hasRules = !spec.functionalChecks().isEmpty()
                || !spec.slos().isEmpty()
                || spec.experiment() != null;
        if (!hasRules) {
            throw new IllegalArgumentException(
                    "Spec YAML must declare at least one functionalCheck, slo, or experiment");
        }
        if (spec.functionalChecks().size() > MAX_CHECKS) {
            throw new IllegalArgumentException("Spec YAML exceeds maximum of " + MAX_CHECKS + " functionalChecks");
        }
        if (spec.slos().size() > MAX_SLOS) {
            throw new IllegalArgumentException("Spec YAML exceeds maximum of " + MAX_SLOS + " slos");
        }

        for (DarkFactorySpec.FunctionalCheck check : spec.functionalChecks()) {
            if (check == null || check.path() == null || check.path().isBlank()) {
                throw new IllegalArgumentException("Each functional check must declare a non-blank path");
            }
            if (!VALID_HTTP_METHODS.contains(check.method())) {
                throw new IllegalArgumentException("Unsupported HTTP method '" + check.method() + "'");
            }
            if (check.expectedStatus() < 100 || check.expectedStatus() > 599) {
                throw new IllegalArgumentException("expectedStatus must be between 100 and 599");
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
            if (!Double.isFinite(slo.threshold())) {
                throw new IllegalArgumentException("SLO threshold must be a finite number");
            }
            if (slo.minSamples() > MAX_MIN_SAMPLES) {
                throw new IllegalArgumentException("SLO minSamples exceeds maximum of " + MAX_MIN_SAMPLES);
            }
        }

        DarkFactorySpec.Experiment exp = spec.experiment();
        if (exp != null) {
            if (exp.metric() == null || exp.metric().isBlank()) {
                throw new IllegalArgumentException("Experiment must declare a non-blank metric");
            }
            if (!Double.isFinite(exp.minLift())) {
                throw new IllegalArgumentException("Experiment minLift must be a finite number");
            }
            if (exp.minSamples() > MAX_MIN_SAMPLES) {
                throw new IllegalArgumentException("Experiment minSamples exceeds maximum of " + MAX_MIN_SAMPLES);
            }
        }
    }
}
