package hledjolf.power;

import hledjolf.power.Method.Active;
import hledjolf.power.api.EffectDescription;
import hledjolf.power.api.EffectDescription.Part;
import hledjolf.power.api.Rating;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rates an effect on zone 1's reference fight, as a delta in points: BuffEffects' rater, lifted, behind the
 * interface BuffEffects described (parts, duration and maximum strength in; points and flags out).
 * <p>
 * Each part is rated as the change it makes to its bearer, signed. A harmful effect's rating is the negative of
 * the bearer's sum, which is what it's worth to the side applying it. A rating is a finite number, a cliff
 * ({@code cliff:<part>}) or unrated with a reason.
 * <ul>
 * <li>{@code message}, {@code intangible} and {@code light} aren't rated, nor are parts with {@code added_by}
 * {@code intangible}. An effect with nothing else is cosmetic, rated 0; {@code intangible} flags {@code escape};</li>
 * <li>{@code outgoing} is a damage ratio; {@code resist} a percent resistance from no base, all incoming damage of
 * that cause (the best case);</li>
 * <li>{@code stat} health: {@code add} is max health, {@code multiply} its ratio; other stats aren't rated;</li>
 * <li>{@code regen} health per second; {@code invulnerable} can't be hurt;</li>
 * <li>{@code instant} health, {@code hit} and {@code damage_over_time} are once-applied values, rated as a fight grade
 * of one cast. Damage is counted after the reference enemy's resistance to its {@code cause}; damage over time is
 * the amount times the ticks in min(duration, fight), the first tick one interval in;</li>
 * <li>a stun ({@code disable_actions} with attack), or {@code outgoing} at 0 or below, stops the bearer's damage:
 * what its opponents gain, as crowd control (a cliff only for the whole fight);</li>
 * <li>{@code speed}, {@code lock_movement} and {@code knockback} are flagged {@code mobility} and add nothing;</li>
 * <li>an active ratio of 0 or below has no finite value: a cliff; so does anything infinite over the whole fight;</li>
 * <li>{@code untranslated} (a game's field its adapter couldn't translate): unrated, {@code untranslated:<field>}.</li>
 * </ul>
 */
public final class EffectRater {
    /** Part types whose numeric amounts a caller's strength scales. */
    static final List<String> SCALED_TYPES = List.of("stat", "instant", "regen", "damage_over_time", "resist", "outgoing", "hit");
    /** Part types that are never rated. */
    static final Set<String> NOT_RATED = Set.of("message", "intangible", "light");

    private final Method.Ref ref;
    private final String scaleVersion;

    public EffectRater(Method.Ref ref, String scaleVersion) {
        this.ref = ref;
        this.scaleVersion = scaleVersion;
    }

    /** A part at a strength: amounts scale; an {@code outgoing} multiplier scales its bonus (1.25 at strength 2 is 1.5). */
    static Part scaled(Part p, double strength) {
        if (!SCALED_TYPES.contains(p.type()) || strength == 1.0) return p;
        String f = p.type().equals("outgoing") ? "multiplier" : "amount";
        double v = p.num(f, 0);
        double nv = p.type().equals("outgoing") ? 1 + (v - 1) * strength : v * strength;
        Map<String, Object> m = new LinkedHashMap<>(p.fields());
        m.put(f, BigDecimal.valueOf(nv).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros());
        return new Part(p.type(), m);
    }

    public Rating rate(EffectDescription e) {
        Set<String> flags = new HashSet<>();
        List<Part> parts = new ArrayList<>();
        for (Part p : e.parts()) {
            if ("intangible".equals(p.type())) flags.add(Rating.ESCAPE);
            if (NOT_RATED.contains(p.type()) || "intangible".equals(p.fields().get("added_by"))) continue;
            parts.add(scaled(p, e.maxStrength()));
        }
        if (parts.isEmpty()) {
            flags.add(Rating.COSMETIC);
            return new Rating(0.0, null, flags, null, scaleVersion);
        }
        Double seconds = e.durationSeconds();
        List<Active> bearer = new ArrayList<>(); // what the bearer gains (or loses)
        List<Active> against = new ArrayList<>(); // what the bearer's opponents gain: the bearer can't hurt them
        List<String> bearerTypes = new ArrayList<>(), againstTypes = new ArrayList<>();
        String unrated = null;
        double once = 1.0; // the bearer's once-applied ratio
        double w = Method.FIGHT_CASTS * Method.referenceCast(ref);
        for (Part p : parts) {
            Active a = null;
            switch (p.type()) {
                case "outgoing": {
                    double m = p.num("multiplier", 1);
                    // Dealing no damage at all is the same as not being able to attack (crowd control).
                    if (m <= 0) {
                        against.add(Method.enemyCannotAttack());
                        againstTypes.add("outgoing");
                    } else {
                        a = new Active(Method.Kind.OUTPUT, m);
                    }
                    break;
                }
                case "resist":
                    a = Method.resistPct(p.num("amount", 0) * 100, ref, 0.0, 1.0);
                    break;
                case "stat":
                    if (!"health".equals(p.str("stat"))) break;
                    a = "multiply".equals(p.str("op")) ? new Active(Method.Kind.SURVIVAL, p.num("amount", 1))
                            : Method.maxHealth(p.num("amount", 0), ref);
                    break;
                case "regen": {
                    if (!"health".equals(p.str("stat"))) break;
                    double amt = p.num("amount", 0);
                    if ("percent".equals(p.str("unit"))) amt = amt * ref.hp() / 100;
                    a = Method.regen(amt / p.num("interval", 1), ref);
                    break;
                }
                case "instant": {
                    if (!"health".equals(p.str("stat"))) break;
                    double share = "percent".equals(p.str("unit")) ? p.num("amount", 0) / 100 : p.num("amount", 0) / ref.hp();
                    once *= share >= 0 ? 1 + share : 1 / (1 - share);
                    break;
                }
                case "hit":
                    once /= 1 + Method.damageAfterResistance(Math.abs(p.num("amount", 0)), p.str("cause"), ref) / w;
                    break;
                case "damage_over_time": {
                    double span = seconds == null ? ref.fightS() : Math.min(seconds, ref.fightS());
                    double interval = p.num("interval", 1);
                    // An interval of 0 is the game running it once (a hit); the first tick lands one interval in.
                    double ticks = interval > 0 ? Math.floor(span / interval + 1e-9) : 1;
                    double damage = Method.damageAfterResistance(Math.abs(p.num("amount", 0)) * ticks, p.str("cause"), ref);
                    once /= 1 + damage / w;
                    break;
                }
                case "invulnerable":
                    a = Method.cannotBeHurt();
                    break;
                case "disable_actions":
                    if (p.strings("actions").contains("attack")) {
                        against.add(Method.enemyCannotAttack());
                        againstTypes.add("disable_actions");
                    }
                    break;
                case "speed":
                case "lock_movement":
                case "knockback":
                    flags.add(Rating.MOBILITY);
                    break;
                case "untranslated":
                    if (unrated == null) unrated = "untranslated:" + p.str("field");
                    break;
                default:
                    break;
            }
            if (a != null) {
                // An active ratio of 0 or below (max health gone, a multiplier of 0) has no step value: a cliff.
                if (!(a.ratio() > 0)) return cliff(p.type(), flags);
                bearer.add(a);
                bearerTypes.add(p.type());
            }
        }
        Method.Fight fb = Method.rate(bearer, seconds, ref, null);
        if (fb.cliff()) return cliff(firstInfinite(bearer, bearerTypes), flags);
        Method.Fight fa = Method.rate(against, seconds, ref, null);
        if (fa.cliff()) return cliff(againstTypes.get(0), flags);
        if (unrated != null) {
            flags.add(Rating.UNRATED);
            return new Rating(null, null, flags, unrated, scaleVersion);
        }
        double gain = Method.steps(fb.outputRatio() * fb.survivalRatio() * once) - Method.steps(fa.outputRatio() * fa.survivalRatio());
        if (!Double.isFinite(gain)) {
            flags.add(Rating.UNRATED);
            return new Rating(null, null, flags, "non_finite", scaleVersion);
        }
        double points = Scale.pointsFromSteps(e.harmful() ? -gain : gain);
        return new Rating(points == 0 ? 0.0 : points, null, flags, null, scaleVersion);
    }

    private Rating cliff(String part, Set<String> flags) {
        flags.add(Rating.CLIFF);
        return new Rating(null, null, flags, "cliff:" + part, scaleVersion);
    }

    private static String firstInfinite(List<Active> parts, List<String> types) {
        for (int k = 0; k < parts.size(); k++) if (Double.isInfinite(parts.get(k).ratio())) return types.get(k);
        return types.isEmpty() ? "survival" : types.get(0);
    }
}
