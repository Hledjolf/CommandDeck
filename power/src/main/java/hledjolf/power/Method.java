package hledjolf.power;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Game Tactics Analysis's method for effects and spells, in steps (one step is ×1.25 in time-to-kill terms), ported
 * from its reference implementation, the version with fight grades and the 2026-11-08 additions (hits and damage
 * over time after resistance, instant heals, harmful effects, damage spells net of swings, escapes). Lifted from
 * BuffEffects' port with the same names, so BuffEffects can call this one instead of its copy.
 * <p>
 * Zone 1's reference fight is the only one so far. Every constant is a calibration point of the method, not a
 * measurement.
 */
public final class Method {
    private Method() {}

    public static final double STEP = 1.25;
    /** A reference cast is worth this many reference weapon hits. */
    public static final double CAST_HITS = 2.0;
    /** The reference enemy's health, in reference casts: what a whole reference fight is worth. */
    public static final double FIGHT_CASTS = 10.0;
    /** Reference casts per full mana pool. */
    public static final double POOL_CASTS = 8.0;
    /** Diminishing returns on crowd control: the window after an application. */
    public static final double DR_WINDOW_S = 15.0;
    /** Seconds a monster keeps hitting someone breaking off without help. */
    public static final double DISENGAGE_S = 5.0;

    /**
     * A zone's reference fight: the player's health and resistance, the fight's length, a reference hit, and the
     * reference enemy's resistance per damage cause (lower case; a cause not listed is resisted 0).
     */
    public record Ref(double hp, double resist, double fightS, double hit, Map<String, Double> resistByCause) {
        public Ref {
            resistByCause = Map.copyOf(resistByCause);
        }

        public Ref(double hp, double resist, double fightS, double hit) {
            this(hp, resist, fightS, hit, Map.of());
        }
    }

    /** Zone 1: a full iron set, an iron sword's light hit; the iron set resists Physical only. */
    public static final Ref ZONE1 = new Ref(146.0, 0.25, 20.0, 12.67, Map.of("physical", 0.25));

    /** What a part does while active: to the bearer's damage output, or to how long they survive. */
    public enum Kind { OUTPUT, SURVIVAL }

    public record Active(Kind kind, double ratio) {}

    /** A fight-level rating: steps is NaN for a cliff (rated infinite). */
    public record Fight(double uptime, double outputRatio, double survivalRatio, double steps, boolean cliff) {}

    public static double steps(double ratio) {
        if (Double.isInfinite(ratio)) return Double.POSITIVE_INFINITY;
        return Math.log(ratio) / Math.log(STEP);
    }

    /** Damage a second the reference player takes after mitigation: they win with half their health left. */
    public static double incomingDps(Ref ref) {
        return 0.5 * ref.hp() / ref.fightS();
    }

    /** The share of the reference fight an effect is active; a re-applicable one is limited by its cooldown. Null duration is the whole fight. */
    public static double uptime(Double durationS, Ref ref, Double cooldownS) {
        double t = ref.fightS();
        if (durationS == null) return 1.0;
        if (cooldownS != null && cooldownS > 0) {
            double active = 0, start = 0;
            while (start < t) {
                active += Math.min(durationS, Math.min(cooldownS, t - start));
                start += cooldownS;
            }
            return Math.min(1.0, active / t);
        }
        return Math.min(1.0, durationS / t);
    }

    static double fightRatioOutput(double active, double u) {
        return 1.0 + u * (active - 1.0);
    }

    static double fightRatioSurvival(double active, double u) {
        double inv = Double.isInfinite(active) ? 0.0 : 1.0 / active;
        double denom = (1.0 - u) + u * inv;
        return denom <= 0 ? Double.POSITIVE_INFINITY : 1.0 / denom;
    }

    // ---------------------------------------------------------------- the active ratios of parts, on the bearer

    public static Active damagePct(double pct) {
        return new Active(Kind.OUTPUT, 1.0 + pct / 100.0);
    }

    public static Active damageFlat(double points, Ref ref) {
        return new Active(Kind.OUTPUT, 1.0 + points / ref.hit());
    }

    /** +pct% resistance to one cause; {@code base} null is the zone's; {@code share} of incoming damage of that cause (1 is the best case). */
    public static Active resistPct(double pct, Ref ref, Double base, double share) {
        double r0 = base == null ? ref.resist() : base;
        double r1 = r0 + pct / 100.0;
        if (r1 >= 1.0) return new Active(Kind.SURVIVAL, Double.POSITIVE_INFINITY);
        double perCause = (1.0 - r0) / (1.0 - r1);
        return new Active(Kind.SURVIVAL, 1.0 / ((1.0 - share) + share / perCause));
    }

    public static Active maxHealth(double points, Ref ref) {
        return new Active(Kind.SURVIVAL, (ref.hp() + points) / ref.hp());
    }

    public static Active regen(double hpPerS, Ref ref) {
        double d = incomingDps(ref);
        if (hpPerS >= d) return new Active(Kind.SURVIVAL, Double.POSITIVE_INFINITY);
        return new Active(Kind.SURVIVAL, d / (d - hpPerS));
    }

    public static Active cannotBeHurt() {
        return new Active(Kind.SURVIVAL, Double.POSITIVE_INFINITY);
    }

    public static Active enemyCannotAttack() {
        return new Active(Kind.SURVIVAL, Double.POSITIVE_INFINITY);
    }

    /** The fight-level rating of an effect made of parts, active for {@code durationS} (null: the whole fight). */
    public static Fight rate(List<Active> parts, Double durationS, Ref ref, Double cooldownS) {
        double u = uptime(durationS, ref, cooldownS);
        double out = 1.0, surv = 1.0;
        for (Active a : parts) {
            if (a.kind() == Kind.OUTPUT) out *= fightRatioOutput(a.ratio(), u);
            else surv *= fightRatioSurvival(a.ratio(), u);
        }
        boolean cliff = Double.isInfinite(surv);
        return new Fight(u, out, surv, cliff ? Double.NaN : steps(out * surv), cliff);
    }

    /**
     * A harmful effect on an enemy, from the caster's side: the bearer's rating flipped, so the enemy's output loss
     * is the caster's gain. NaN for a cliff.
     */
    public static double harmfulSteps(List<Active> parts, Double durationS, Ref ref, Double cooldownS) {
        Fight f = rate(parts, durationS, ref, cooldownS);
        return f.cliff() ? Double.NaN : -f.steps();
    }

    // ------------------------------------------------------------------------------------------- spells

    public static double areaTargets(double radius, double pack) {
        return Math.min(pack, 1.0 + 0.15 * radius * radius);
    }

    public static double referenceCast(Ref ref) {
        return CAST_HITS * ref.hit();
    }

    /** An effect payload's damage-equivalent value: the share of a reference fight it buys. Infinite for a cliff. */
    public static double effectValue(Fight r, Ref ref) {
        if (r.cliff()) return Double.POSITIVE_INFINITY;
        return (r.outputRatio() * r.survivalRatio() - 1.0) * FIGHT_CASTS * referenceCast(ref);
    }

    /** A spell's grade per cast: a cast worth one reference cast is grade 0. */
    public static double spellGrade(double value, Ref ref) {
        return steps(value / referenceCast(ref));
    }

    /** Cost multiplier for a gate that holds a share {@code p} of the time. */
    public static double gateMultiplier(double p) {
        return Math.pow(p, 0.5);
    }

    /** Mana cost in reference casts (a grade-0 spell costs 1); gates discount it. */
    public static double spellCost(double value, Ref ref, double... gatePs) {
        double c = Math.pow(value / referenceCast(ref), 1.28);
        for (double p : gatePs) c *= gateMultiplier(p);
        return c;
    }

    /** How many times a spell is cast in the reference fight, by its cooldown (or a cast time of 1 s) and the mana pool. */
    public static int castsInFight(Ref ref, Double cost, Double cooldownS) {
        double t = ref.fightS();
        int byTime = cooldownS != null && cooldownS > 0 ? 1 + (int) Math.floor(t / cooldownS) : (int) Math.floor(t / 1.0);
        int byMana = cost != null && cost > 0 ? (int) Math.floor(POOL_CASTS / cost) : byTime;
        return Math.max(1, Math.min(byTime, byMana));
    }

    /** Steps a spell (or a once-applied effect such as an instant heal or a hit) adds to the reference fight. */
    public static double fightGrade(double valuePerCast, int casts, Ref ref) {
        double w = FIGHT_CASTS * referenceCast(ref);
        return steps(1.0 + casts * valuePerCast / w);
    }

    /** Seconds a crowd-control effect is active on one target in the reference fight, recast every cooldown, with diminishing returns. */
    public static double ccUptime(double durationS, Ref ref, Double cooldownS, boolean diminishing) {
        double t = ref.fightS();
        if (cooldownS == null || cooldownS <= 0) return Math.min(durationS, t);
        double total = 0, now = 0;
        int chain = 0;
        Double last = null;
        while (now < t) {
            if (diminishing && last != null && now - last < DR_WINDOW_S) chain++;
            else chain = 0;
            if (chain <= 2) {
                double d = durationS / (1 << chain);
                total += Math.min(d, t - now);
                last = now;
            }
            now += Math.max(cooldownS, 0.001);
        }
        return Math.min(total, t);
    }

    public static double ccFightGrade(double durationS, Ref ref, Double cooldownS, double shareCaught, boolean diminishing) {
        double u = ccUptime(durationS, ref, cooldownS, diminishing) / ref.fightS();
        double removed = u * Math.min(1.0, shareCaught);
        return removed >= 1.0 ? Double.POSITIVE_INFINITY : steps(1.0 / (1.0 - removed));
    }

    public static double expectedShareCaught(double targets, double pack) {
        return Math.min(1.0, targets / pack);
    }

    // ------------------------------------------------------------- damage, heals, damage spells and escapes

    /** A damage payload after the reference enemy's resistance to its cause. */
    public static double damageAfterResistance(double amount, String cause, Ref ref) {
        Double r = cause == null ? null : ref.resistByCause().get(cause.toLowerCase(Locale.ROOT));
        return amount * (1.0 - (r == null ? 0.0 : r));
    }

    /** Instant damage, such as a hit: {@code steps(1 + casts × damage / W)}, the damage after resistance. */
    public static double hitGrade(double damage, Ref ref, int casts) {
        return steps(1.0 + casts * damage / (FIGHT_CASTS * referenceCast(ref)));
    }

    /** An instant heal: {@code steps(1 + casts × healed / the bearer's reference max health)}. */
    public static double instantHealGrade(double points, Ref ref, int casts) {
        return steps(1.0 + casts * points / ref.hp());
    }

    /**
     * Damage over time inside the reference fight: the amount times the ticks in min(duration, fight), the first
     * tick one interval after applying. Null duration is the whole fight. Rated like a hit.
     */
    public static double dotDamage(double amount, double intervalS, Double durationS, Ref ref) {
        double window = durationS == null ? ref.fightS() : Math.min(durationS, ref.fightS());
        return amount * Math.floor(window / intervalS + 1e-9);
    }

    /** The reference swing rate: the reference enemy killed by swinging in the fight's length. */
    public static double weaponDps(Ref ref) {
        return FIGHT_CASTS * referenceCast(ref) / ref.fightS();
    }

    /** A damage spell's placement against the reference enemy, casting while mana lasts and swinging in the gaps. */
    public record DamageSpell(double ttkS, int casts, double fightGrade, boolean worseThanSwinging) {}

    /**
     * A damage spell's placement, net of the swings given up: grade = steps(fight / time to kill). A spell that does
     * less per cycle than swinging is never cast, grade 0. {@code cost} null is a free spell.
     */
    public static DamageSpell damageSpellGrade(double valuePerCast, Ref ref, Double cost, Double cooldownS, double castS) {
        double w = FIGHT_CASTS * referenceCast(ref), t = ref.fightS(), dps = weaponDps(ref);
        double cycle = Math.max(castS, cooldownS == null ? 0.0 : cooldownS);
        double perCycle = valuePerCast + (cycle - castS) * dps;
        if (perCycle <= cycle * dps) return new DamageSpell(t, 0, 0.0, true);
        double nMana = cost != null && cost != 0 ? Math.floor(POOL_CASTS / cost + 1e-9) : Double.POSITIVE_INFINITY;
        double nNeed = w / perCycle;
        double ttk;
        int casts;
        if (nNeed <= nMana) {
            ttk = nNeed * cycle;
            casts = (int) Math.ceil(nNeed - 1e-9);
        } else {
            ttk = nMana * cycle + (w - nMana * perCycle) / dps;
            casts = (int) nMana;
        }
        return new DamageSpell(ttk, casts, steps(t / ttk), false);
    }

    /** What casting a non-damage spell costs in output: the fight runs {@code casts × castS} seconds longer. */
    public static double swingCostSteps(int casts, double castS, Ref ref) {
        double t = ref.fightS();
        return -steps((t + casts * castS) / t);
    }

    /** An escape's worth: the health saved breaking off a fight, rated as an instant heal of it. */
    public record Escape(double healthSaved, double fightGrade, double value) {}

    public static Escape escapeGrade(double durationS, Ref ref) {
        double saved = Math.min(durationS, DISENGAGE_S) * incomingDps(ref);
        return new Escape(saved, instantHealGrade(saved, ref, 1), saved / ref.hp() * FIGHT_CASTS * referenceCast(ref));
    }

    /** Python's round(x, n), close enough for the vectors' printed precision. */
    public static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.rint(v * f) / f;
    }
}
