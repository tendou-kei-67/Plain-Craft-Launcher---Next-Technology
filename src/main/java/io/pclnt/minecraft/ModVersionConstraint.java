package io.pclnt.minecraft;

import java.math.BigInteger;
import java.util.regex.Pattern;
import org.apache.maven.artifact.versioning.ComparableVersion;

/** The different constraint dialects declared by mod metadata. */
final class ModVersionConstraint {
    private static final Pattern MAVEN_RANGE = Pattern.compile("([\\[(])([^,\\])]*)(?:,([^\\])]*))?([\\])])");
    private static final Pattern SEMANTIC = Pattern.compile("(?i)v?([0-9]+(?:\\.[0-9]+)*)(?:-([0-9a-z.-]+))?(?:\\+[0-9a-z.-]+)?");
    private static final Pattern PREDICATE = Pattern.compile("(>=|<=|>|<|=|~|\\^)?(.+)");

    private ModVersionConstraint() {}

    static boolean accepts(String range, String version, String loader) {
        if (range.isBlank() || range.equals("*") || version.isBlank() || version.contains("${")) return true;
        for (String alternative : range.split("\\|\\|")) {
            String term = alternative.strip();
            if (term.isEmpty()) continue;
            if (term.startsWith("[") || term.startsWith("(")) {
                if (mavenRange(term, version)) return true;
            } else if (loader.matches("Forge|NeoForge") && !term.matches(".*[><~^*].*")) {
                if (compareMaven(version, term) >= 0) return true;
            } else if (semanticRange(term, version)) {
                return true;
            }
        }
        return false;
    }

    private static boolean mavenRange(String range, String version) {
        var matcher = MAVEN_RANGE.matcher(range);
        boolean accepted = false;
        int end = 0;
        while (matcher.find()) {
            String gap = range.substring(end, matcher.start());
            if (!(end == 0 ? gap.isBlank() : gap.strip().equals(","))) return false;
            end = matcher.end();
            String lower = matcher.group(2).strip();
            String upper = matcher.group(3);
            if (upper == null) {
                accepted |= matcher.group(1).equals("[") && matcher.group(4).equals("]")
                        && !lower.isEmpty() && compareMaven(version, lower) == 0;
            } else {
                upper = upper.strip();
                int min = lower.isEmpty() ? 1 : compareMaven(version, lower);
                int max = upper.isEmpty() ? -1 : compareMaven(version, upper);
                accepted |= (min > 0 || min == 0 && matcher.group(1).equals("["))
                        && (max < 0 || max == 0 && matcher.group(4).equals("]"));
            }
        }
        return accepted && range.substring(end).isBlank();
    }

    private static boolean semanticRange(String range, String version) {
        for (String fragment : range.replaceAll("([=<>~^])\\s+", "$1").split("\\s+")) {
            if (fragment.equals("*")) continue;
            var matcher = PREDICATE.matcher(fragment);
            if (!matcher.matches()) return false;
            String operator = matcher.group(1) == null ? "=" : matcher.group(1);
            String bound = matcher.group(2);
            if (bound.matches("(?i)v?\\d+(?:\\.\\d+)*\\.[*x]")) {
                if (!wildcardMatches(version, bound)) return false;
                continue;
            }
            int order = compareSemantic(version, bound);
            boolean accepted = switch (operator) {
                case ">" -> order > 0;
                case ">=" -> order >= 0;
                case "<" -> order < 0;
                case "<=" -> order <= 0;
                case "~", "^" -> order >= 0 && withinCompatibleVersion(version, bound, operator.equals("^"));
                default -> order == 0;
            };
            if (!accepted) return false;
        }
        return true;
    }

    private static boolean wildcardMatches(String version, String bound) {
        var actual = SEMANTIC.matcher(version);
        if (!actual.matches()) return false;
        var prefix = bound.replaceFirst("(?i)^v", "").split("\\.");
        var parts = actual.group(1).split("\\.");
        for (int index = 0; index < prefix.length - 1; index++) {
            if (!component(parts, index).equals(new BigInteger(prefix[index]))) return false;
        }
        return true;
    }

    private static boolean withinCompatibleVersion(String version, String bound, boolean caret) {
        var actual = SEMANTIC.matcher(version);
        var minimum = SEMANTIC.matcher(bound);
        if (!actual.matches() || !minimum.matches()) return false;
        var left = actual.group(1).split("\\.");
        var right = minimum.group(1).split("\\.");
        int fixed = caret ? 1 : Math.min(2, right.length);
        if (caret) {
            while (fixed < right.length && component(right, fixed - 1).signum() == 0) fixed++;
        }
        for (int index = 0; index < fixed; index++) {
            if (!component(left, index).equals(component(right, index))) return false;
        }
        return true;
    }

    static int compareMaven(String left, String right) {
        return new ComparableVersion(left.replaceFirst("(?i)^v(?=\\d)", "")).compareTo(
                new ComparableVersion(right.replaceFirst("(?i)^v(?=\\d)", "")));
    }

    static int compareSemantic(String left, String right) {
        var a = SEMANTIC.matcher(left);
        var b = SEMANTIC.matcher(right);
        if (!a.matches() || !b.matches()) return left.compareTo(right);
        var x = a.group(1).split("\\.");
        var y = b.group(1).split("\\.");
        for (int index = 0; index < Math.max(x.length, y.length); index++) {
            int order = component(x, index).compareTo(component(y, index));
            if (order != 0) return order;
        }
        if (a.group(2) == null) return b.group(2) == null ? 0 : 1;
        if (b.group(2) == null) return -1;
        var prereleaseA = a.group(2).split("\\.");
        var prereleaseB = b.group(2).split("\\.");
        for (int index = 0; index < Math.min(prereleaseA.length, prereleaseB.length); index++) {
            String first = prereleaseA[index], second = prereleaseB[index];
            boolean firstNumber = first.matches("\\d+"), secondNumber = second.matches("\\d+");
            int order = firstNumber && secondNumber ? new BigInteger(first).compareTo(new BigInteger(second))
                    : firstNumber != secondNumber ? firstNumber ? -1 : 1 : first.compareTo(second);
            if (order != 0) return order;
        }
        return Integer.compare(prereleaseA.length, prereleaseB.length);
    }

    private static BigInteger component(String[] version, int index) {
        return index < version.length ? new BigInteger(version[index]) : BigInteger.ZERO;
    }
}
