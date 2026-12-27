package io.github.nondirectional.nonchain.agent;

import java.text.Normalizer;

/** Canonical logical names. Reject aliases instead of normalizing or resolving them against a host path. */
final class PersonalNames {
    private PersonalNames() {}

    static String path(String path) {
        if (path == null || path.isEmpty() || path.length() > 1024) {
            throw new IllegalArgumentException("Invalid workspace path");
        }
        for (var part : path.split("/", -1)) {
            name(part);
        }
        return path;
    }

    static String name(String value) {
        if (value == null || value.isEmpty() || value.length() > 255 || value.startsWith(".") || value.endsWith(".")
                || !Normalizer.isNormalized(value, Normalizer.Form.NFKC)
                || !value.codePoints().allMatch(PersonalNames::allowed)) {
            throw new IllegalArgumentException("Invalid personal data name");
        }
        return value;
    }

    private static boolean allowed(int c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.';
    }
}
