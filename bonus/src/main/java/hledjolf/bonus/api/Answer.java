package hledjolf.bonus.api;

import java.util.List;

/**
 * A bonus, with how it was reached.
 *
 * @param value the bonus to use, after the curve and the cap
 * @param sum before the curve (floored at the kind's floor)
 * @param contributions each rule and provider that took part, sorted by owner and then name
 * @param fingerprint the first 16 hex characters of the SHA-256 of what took part; {@code ""} when nothing did
 * @param partial true when the question ran out of its budget and some contributions were skipped
 * @param reason set when the answer is 0 for a reason ("unknown kind", "no actor"), else null
 */
public record Answer(double value, double sum, List<Contribution> contributions, String fingerprint, boolean partial, String reason) {
    public Answer {
        contributions = List.copyOf(contributions);
    }

    /**
     * One contribution that took part.
     *
     * @param provider true for a provider, false for a rule
     * @param group its group, or null
     * @param counted false when a larger bonus (or a worse penalty) in its group won
     */
    public record Contribution(String owner, String name, boolean provider, String group, double value, boolean counted) {}
}
