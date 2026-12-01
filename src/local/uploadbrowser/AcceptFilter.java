package local.uploadbrowser;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Understands the "accept" attribute of a web page's file input. Plain Java. */
class AcceptFilter {
    private final List<String> rules = new ArrayList<>();

    AcceptFilter(String[] accept) {
        if (accept == null) return;
        for (String group : accept) {
            if (group == null) continue;
            for (String part : group.split(",")) {
                String rule = part.trim().toLowerCase(Locale.ROOT);
                if (rule.startsWith(".") || rule.contains("/")) rules.add(rule);
            }
        }
    }

    boolean acceptsEverything() {
        return rules.isEmpty() || rules.contains("*/*");
    }

    boolean matches(String fileName, String mimeType) {
        if (acceptsEverything()) return true;
        String name = fileName.toLowerCase(Locale.ROOT);
        for (String rule : rules) {
            if (rule.startsWith(".")) {
                if (name.endsWith(rule)) return true;
            } else if (rule.endsWith("/*")) {
                if (mimeType.startsWith(rule.substring(0, rule.length() - 1))) return true;
            } else if (rule.equals(mimeType)) {
                return true;
            }
        }
        return false;
    }

    String describe() {
        StringBuilder out = new StringBuilder();
        for (String rule : rules) {
            if (out.length() > 0) out.append(", ");
            out.append(rule);
        }
        return out.length() > 60 ? out.substring(0, 57) + "..." : out.toString();
    }
}
