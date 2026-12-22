package dev.crosscurrent.link;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The commands a master accepts. It sends these to the GUI, so the GUI never has its own list.
 * A pattern looks like "/region move &lt;region&gt; &lt;worker&gt;", and options holds what each
 * placeholder can be right now.
 */
public record CommandSet(List<String> patterns, Map<String, List<String>> options) {

    /** What could come next, given everything typed so far. */
    public List<String> suggest(String typed) {
        if (!typed.startsWith("/")) return List.of();
        String[] words = typed.split(" +", -1);
        int last = words.length - 1;
        List<String> found = new ArrayList<>();
        for (String pattern : patterns) {
            String[] parts = pattern.split(" ");
            if (parts.length <= last || !matches(parts, words, last)) continue;
            for (String option : choices(parts[last])) {
                if (option.startsWith(words[last].toLowerCase(Locale.ROOT)) && !found.contains(option)) found.add(option);
            }
        }
        return found;
    }

    public boolean isComplete(String command) {
        String[] words = command.trim().split(" +");
        return patterns.stream().map(p -> p.split(" "))
                .anyMatch(parts -> parts.length == words.length && matches(parts, words, words.length));
    }

    private boolean matches(String[] parts, String[] words, int count) {
        for (int i = 0; i < count; i++) if (!choices(parts[i]).contains(words[i])) return false;
        return true;
    }

    private List<String> choices(String part) {
        return options.getOrDefault(part, List.of(part));
    }
}
