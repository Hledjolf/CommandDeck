package hledjolf.power;

/**
 * The power scale itself, game-independent: points are {@code 1000 × log10(power / the game's fresh player's)}.
 * One step (×1.25) is 96.91 points, 100 points is one decibel, 1000 points is ×10. Points are logarithmic, so a
 * difference is a ratio wherever it sits, and an effect's rating is a delta added to its bearer's points.
 * Computed as floats; rounded only for what players see ({@link #display(double)}).
 */
public final class Scale {
    private Scale() {}

    /** The scale's {@code format_version} this port implements. */
    public static final String FORMAT_VERSION = "0.1";
    public static final double STEP = 1.25;
    public static final double POINTS_PER_STEP = 1000.0 * Math.log10(STEP);
    public static final double POINTS_PER_DB = 100.0;

    /** Power ratio against the fresh player to points. */
    public static double pointsFromRatio(double ratio) {
        return 1000.0 * Math.log10(ratio);
    }

    public static double ratioFromPoints(double points) {
        return Math.pow(10.0, points / 1000.0);
    }

    /** Steps (log base 1.25) to points: for levels above the fresh player and for deltas alike. */
    public static double pointsFromSteps(double steps) {
        return POINTS_PER_STEP * steps;
    }

    public static double stepsFromPoints(double points) {
        return points / POINTS_PER_STEP;
    }

    public static double dbFromPoints(double points) {
        return points / POINTS_PER_DB;
    }

    /** What players see: whole points, never below 0. Rounds half to even, as the reference implementation does. */
    public static long display(double points) {
        return Math.max(0, (long) Math.rint(points));
    }

    // ----------------------------------------------------------------------------------------- Hytale's anchor

    /**
     * A Hytale player's points from their armor's and weapon's grades (steps against iron): the fresh player, with
     * no armor and a crude sword, is PR 0, and a player's points are 96.91 × PR, PR = armor + weapon + 5, unrounded.
     */
    public static double hytalePlayerPoints(double armorGrade, double weaponGrade, double prOffset) {
        return pointsFromSteps(armorGrade + weaponGrade + prOffset);
    }

    /**
     * An item's points, like an item level: those of a player whose armor and weapon are both at the item's grade.
     * So a player's points are the mean of their armor's and their weapon's item points.
     */
    public static double hytaleItemPoints(double grade, double prOffset) {
        return pointsFromSteps(2.0 * grade + prOffset);
    }

    // ------------------------------------------------------------- stack counts, proposed for 0.2 (not in 0.1)

    /** The shape of the proposed count rule between a stack of 1 and the trivializing amount. */
    public enum StackShape { LOG, LINEAR }

    /**
     * The points of a stack of {@code count} of one item under the count rule proposed for scale 0.2: the item's own
     * points at 1, one tier up ({@code upPoints}) at the trivializing amount and above, interpolated in between. An
     * item with no amount (null) never climbs. Scale 0.1 has no count rule, so ratings don't use this yet; it's
     * here so the port is checked against the proposal's vectors.
     */
    public static double stackPoints(double ownPoints, double upPoints, long count, Long trivializingAmount, StackShape shape) {
        if (trivializingAmount != null && count >= trivializingAmount) return upPoints;
        if (count <= 1 || trivializingAmount == null) return ownPoints;
        double f = shape == StackShape.LOG ? Math.log(count) / Math.log(trivializingAmount)
                : (count - 1.0) / (trivializingAmount - 1.0);
        return ownPoints + (upPoints - ownPoints) * f;
    }
}
