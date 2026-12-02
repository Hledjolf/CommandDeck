package hledjolf.bonus.api;

/**
 * A bonus that comes from code, asked for its value at the moment of a question: for bonuses that grow with
 * something ("+1% per point of Hunting, up to +25%"). Runs on the asker's world thread, mustn't change the game, and
 * has a condition evaluator's budget. One that throws, runs late or returns something outside -10..10 gives no
 * contribution, and is logged with its owner's name.
 */
@FunctionalInterface
public interface Provider {
    /** The value now, from -10 to 10; null for no contribution. */
    Double value(BonusQuestion q);
}
