package com.antunes.remote;

import java.util.ArrayList;
import java.util.List;

/**
 * A routine: a name and a few steps that the remote does by itself, one after the other. No Android code here, so it can
 * be tested on a computer. Saved as text, one routine per line: name, tab, steps separated by ";".
 * Steps: app=package, vol=+5 or vol=-5, key=code, wait=seconds, sleep=minutes.
 */
final class Routine {
    static final int MAX_STEPS = 12;
    String name;
    final List<String> steps = new ArrayList<>();

    Routine(String name) { this.name = clean(name); }

    static String clean(String s) { return s.replaceAll("[\\t\\n\\r;]", " ").trim(); }

    static List<Routine> parse(String saved) {
        List<Routine> out = new ArrayList<>();
        for (String line : (saved == null ? "" : saved).split("\n")) {
            int t = line.indexOf('\t');
            if (t <= 0) continue;
            Routine r = new Routine(line.substring(0, t));
            for (String s : line.substring(t + 1).split(";")) if (valid(s) && r.steps.size() < MAX_STEPS) r.steps.add(s);
            if (!r.steps.isEmpty()) out.add(r);
        }
        return out;
    }

    static String save(List<Routine> all) {
        StringBuilder b = new StringBuilder();
        for (Routine r : all) b.append(clean(r.name)).append('\t').append(String.join(";", r.steps)).append('\n');
        return b.toString();
    }

    static boolean valid(String s) {
        if (s.startsWith("app=")) return s.matches("app=[\\w.]+");
        return s.matches("vol=[+-]\\d{1,2}|key=\\d{1,3}|wait=\\d{1,2}|sleep=\\d{1,3}");
    }

    static String kind(String step) { return step.substring(0, step.indexOf('=')); }

    static String arg(String step) { return step.substring(step.indexOf('=') + 1); }

    static int number(String step) { return Integer.parseInt(arg(step).replace("+", "")); }

    /** How long to give the TV after a step, before the next one, in milliseconds. */
    static long pause(String step) {
        switch (kind(step)) {
            case "app": return 2500;
            case "wait": return number(step) * 1000L;
            case "sleep": return 0;
            default: return 500;
        }
    }
}
