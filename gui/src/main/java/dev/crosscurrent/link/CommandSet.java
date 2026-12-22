package dev.crosscurrent.link;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The commands a master accepts. It sends these to the GUI, so the GUI never has its own list.
 * A pattern looks like "/region move &lt;region&gt; &lt;worker&gt;", and options holds what each
 * placeholder can be right now.
 *
 * <p>Words can be typed short, as long as it's clear what they mean: "a" for "worker-a", or "dr" for
 * "drain".
 */
public record CommandSet(List<String> patterns, Map<String, List<String>> options) {
    private static final int NO_MATCH = 9;

    /** What could come next, given everything typed so far. The best match is first. */
    public List<String> suggest(String typed) {
        if (!typed.startsWith("/")) return List.of();
        String[] words = expand(typed, false).split(" +", -1);
        int last = words.length - 1;
        return choices(words, last).stream().filter(option -> match(option, words[last]) != NO_MATCH)
                .sorted(Comparator.comparingInt(option -> match(option, words[last]))).toList();
    }

    /** The same command with every short word written out, up to the first one that isn't clear. */
    public String expand(String typed) {
        return expand(typed, true);
    }

    private String expand(String typed, boolean lastToo) {
        if (!typed.startsWith("/")) return typed;
        String[] words = typed.split(" +", -1);
        for (int i = 0; i < words.length && !words[i].isEmpty() && (lastToo || i < words.length - 1); i++) {
            String full = theOne(choices(words, i), words[i]);
            if (full == null) break;
            words[i] = full;
        }
        return String.join(" ", words);
    }

    public boolean isComplete(String command) {
        String[] words = command.trim().split(" +");
        return patterns.stream().map(p -> p.split(" "))
                .anyMatch(parts -> parts.length == words.length && matches(parts, words, words.length));
    }

    /** Everything that can be at this place, after the words before it. */
    private List<String> choices(String[] words, int index) {
        List<String> found = new ArrayList<>();
        for (String pattern : patterns) {
            String[] parts = pattern.split(" ");
            if (parts.length <= index || !matches(parts, words, index)) continue;
            for (String option : choices(parts[index])) if (!found.contains(option)) found.add(option);
        }
        return found;
    }

    private boolean matches(String[] parts, String[] words, int count) {
        for (int i = 0; i < count; i++) if (!choices(parts[i]).contains(words[i])) return false;
        return true;
    }

    private List<String> choices(String part) {
        return options.getOrDefault(part, List.of(part));
    }

    /**
     * The only option this can mean, or null. A whole name wins, then the only one that ends with it, and
     * then the only one that fits at all.
     */
    private static String theOne(List<String> choices, String typed) {
        List<String> fits = choices.stream().filter(option -> match(option, typed) != NO_MATCH).toList();
        for (int match = 0; match <= 1; match++) {
            int wanted = match;
            List<String> best = fits.stream().filter(option -> match(option, typed) == wanted).toList();
            if (!best.isEmpty()) return best.size() == 1 ? best.get(0) : null;
        }
        return fits.size() == 1 ? fits.get(0) : null;
    }

    /**
     * How well an option fits: 0 is the whole name, 1 the end of it ("a" for "worker-a"), 2 the start, and
     * 3 the start of its end ("wor" for "vm-worker-a").
     */
    private static int match(String option, String typed) {
        String word = typed.toLowerCase(Locale.ROOT);
        if (option.equals(word)) return 0;
        // Regions are split at the dots, because a dash there is a minus sign.
        char separator = option.indexOf('.') >= 0 ? '.' : '-';
        int best = option.startsWith(word) ? 2 : NO_MATCH;
        for (int at = option.indexOf(separator); at >= 0; at = option.indexOf(separator, at + 1)) {
            String end = option.substring(at + 1);
            if (word.isEmpty()) break;
            if (end.equals(word)) return 1;
            if (end.startsWith(word)) best = Math.min(best, 3);
        }
        return best;
    }
}
