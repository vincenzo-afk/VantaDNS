package com.vantadns.app;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Whitelist-based validation of an imported settings backup (pure Java, unit-tested).
 *
 * Only known keys are accepted, each with its exact type and range; domains and package names
 * are syntax-checked. Unknown keys (stats, timestamps, update state) are ignored. Any invalid
 * value rejects the whole backup, so nothing is written from a partly-bad file.
 */
final class BackupValidator {
    static final int MAX_ENTRIES = 10_000;

    static final Set<String> BOOL_KEYS = new HashSet<>(Arrays.asList(
            "capture", "decoys", "digest", "eco", "guard", "list_auto", "prefetch", "strict",
            "tunnel", "tunnelBlock", "uncloak", "vpn_disclosed", "eco_asked", "smart", "smartAutoDone", "fp_block", "tele_block", "fpt_block", "rebind",
            "ech_strip", "single_dns"));
    private static final Pattern PKG = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");

    private BackupValidator() { }

    /**
     * @param raw      backup settings; arrays must be given as {@code List<Object>}
     * @param extraBools additional boolean keys (blocklist categories)
     * @param profiles number of resolver profiles
     * @return the values to write (Boolean, Integer or {@code Set<String>})
     */
    static Map<String, Object> validate(Map<String, Object> raw, Set<String> extraBools, int profiles) {
        Map<String, Object> out = new HashMap<>();
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (BOOL_KEYS.contains(k) || extraBools.contains(k)) {
                if (!(v instanceof Boolean)) throw new IllegalArgumentException("invalid value for " + k);
                out.put(k, v);
            } else if (k.equals("profile") || k.equals("tab")) {
                if (!(v instanceof Integer)) throw new IllegalArgumentException("invalid value for " + k);
                int n = (Integer) v, max = k.equals("profile") ? profiles - 1 : 4;
                if (n < 0 || n > max) throw new IllegalArgumentException(k + " out of range");
                out.put(k, n);
            } else if (k.equals("allow") || k.equals("block") || k.equals("bypassApps") || k.equals("strictApps") || k.equals("smartApps")) {
                if (!(v instanceof List)) throw new IllegalArgumentException("invalid value for " + k);
                List<?> a = (List<?>) v;
                if (a.size() > MAX_ENTRIES) throw new IllegalArgumentException(k + " has too many entries");
                boolean domains = k.equals("allow") || k.equals("block");
                Set<String> set = new HashSet<>();
                for (Object item : a) {
                    if (!(item instanceof String)) throw new IllegalArgumentException("invalid entry in " + k);
                    String s = (String) item;
                    if (domains) {
                        s = s.trim().toLowerCase(Locale.ROOT);
                        if (!Blocklist.validDomain(s)) throw new IllegalArgumentException("invalid domain in " + k + ": " + item);
                    } else if (s.length() > 255 || !PKG.matcher(s).matches()) {
                        throw new IllegalArgumentException("invalid package in " + k + ": " + item);
                    }
                    set.add(s);
                }
                out.put(k, set);
            }
        }
        return out;
    }
}
