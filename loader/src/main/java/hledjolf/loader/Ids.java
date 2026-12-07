package hledjolf.loader;

import java.util.regex.Pattern;

/** Content ids: {@code <mod id>/<id>}, the mod id running to the last slash. */
final class Ids {
    /** The folder for content no mod owns, which is its mod id too. */
    static final String DEFAULT = "default";
    private static final Pattern SHORT = Pattern.compile("^[^/\\s]+$");
    static final Pattern FULL = Pattern.compile("^[^/\\s]+(/[^/\\s]+)*/[^/\\s]+$");

    private Ids() {}

    /** An id as a file writes it for its own mod. */
    static boolean isShort(String id) {
        return id != null && SHORT.matcher(id).matches();
    }

    static boolean isFull(String id) {
        return id != null && FULL.matcher(id).matches();
    }

    static String modOf(String full) {
        return full.substring(0, full.lastIndexOf('/'));
    }

    static String localOf(String full) {
        return full.substring(full.lastIndexOf('/') + 1);
    }

    /** A mod id as a folder's name: what file systems don't take becomes {@code _} ({@code Hledjolf:CalendarSeasons}). */
    static String folder(String modId) {
        return modId.replaceAll("[\\\\/:*?\"<>|\\s]", "_");
    }

    /** The release of a version, without its build tag: {@code 1.2.0+dev.63} and {@code 1.2.0} are one for an override. */
    static String release(String version) {
        if (version == null) return "";
        int plus = version.indexOf('+');
        return plus < 0 ? version : version.substring(0, plus);
    }

    /** Whether {@code a} is an older version than {@code b}; null when they can't be compared or are the same. */
    static Boolean older(String a, String b) {
        String[] x = release(a).split("-", 2), y = release(b).split("-", 2);
        String[] m = x[0].split("\\."), n = y[0].split("\\.");
        try {
            for (int i = 0; i < Math.max(m.length, n.length); i++) {
                long p = i < m.length ? Long.parseLong(m[i]) : 0, q = i < n.length ? Long.parseLong(n[i]) : 0;
                if (p != q) return p < q;
            }
        } catch (NumberFormatException e) {
            return release(a).equals(release(b)) ? null : release(a).compareTo(release(b)) < 0;
        }
        if (x.length != y.length) return x.length > y.length;
        if (x.length == 1 || x[1].equals(y[1])) return null;
        return x[1].compareTo(y[1]) < 0;
    }
}
