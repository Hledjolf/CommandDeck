package hledjolf.loot;

/**
 * The arithmetic of scale rules: summed values per axis go through one diminishing curve, and counts are whole with
 * the fraction as a chance of one more.
 */
public final class Curve {
    private Curve() {}

    /** Sums within this of a whole number count as that number, so 4 x 1.25 is 5 and not 4.999... */
    static final double EPSILON = 1e-9;

    /**
     * The bonus a sum gives: {@code cap x (1 - e^(-s / cap))} for a positive sum, never reaching {@code cap}; a
     * negative sum is used as it is, floored at {@code floor} (-1 for quantity, 0 for extra rolls). A cap of 0 or less
     * gives no bonus.
     */
    public static double bonus(double sum, double cap, double floor) {
        if (sum <= 0) return Math.max(sum, floor);
        if (!(cap > 0)) return 0;
        return cap * (1 - Math.exp(-sum / cap));
    }

    /** A quantity sum's bonus: floored at -1. */
    public static double quantity(double sum, double cap) {
        return bonus(sum, cap, -1);
    }

    /** An extra-roll sum's bonus: floored at 0. */
    public static double extraRoll(double sum, double cap) {
        return bonus(sum, cap, 0);
    }

    /** A number split into its whole part and the fraction left (the chance of one more). Never negative. */
    public record Split(long whole, double fraction) {}

    public static Split split(double x) {
        if (!(x > 0)) return new Split(0, 0);
        double r = Math.rint(x);
        if (Math.abs(x - r) < EPSILON) return new Split((long) r, 0);
        double w = Math.floor(x);
        return new Split((long) w, x - w);
    }

    /** {@code n} items scaled by a bonus: {@code n x (1 + b)}, as a whole count and the chance of one more. */
    public static Split scaled(long n, double bonus) {
        return split(n * (1 + bonus));
    }

    /** Round half up, as the game rounds a {@code multiple}'s passes. */
    public static long roundHalfUp(double x) {
        return (long) Math.floor(x + 0.5);
    }
}
