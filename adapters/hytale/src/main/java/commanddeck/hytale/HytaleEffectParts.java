package commanddeck.hytale;

import hledjolf.power.api.EffectDescription;
import hledjolf.power.api.EffectDescription.Part;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A Hytale effect asset ({@code EntityEffect}) in the neutral parts the power ratings read, the way BuffEffects
 * translates the game's own effects (lifted from its translator, without the looks). What the game does, from its
 * bytecode: an effect's damage and stat changes run every {@code DamageCalculatorCooldown} seconds, or once when
 * that's 0; so with a cooldown they're {@code damage_over_time} and {@code regen}, without, {@code hit} and
 * {@code instant}. The asset's protected fields are read by reflection, so other mods' changes to it count.
 */
final class HytaleEffectParts {
    private HytaleEffectParts() {}

    static final Map<String, String> ACTIONS = Map.of("Primary", "attack", "Secondary", "secondary", "Ability1", "ability1",
            "Ability2", "ability2", "Ability3", "ability3", "Use", "use", "Dodge", "dodge", "Pickup", "pickup");

    /**
     * An effect as its user gets it.
     *
     * @param seconds a duration that overrides the asset's (an interaction's), or null
     */
    static EffectDescription describe(Object effect, Double seconds) {
        List<Part> parts = new ArrayList<>();
        boolean infinite = Boolean.TRUE.equals(get(effect, "infinite"));
        Object dur = get(effect, "duration");
        Double duration = infinite ? null : seconds != null ? seconds : dur instanceof Number ? ((Number) dur).doubleValue() : 0.0;
        Object cdv = get(effect, "damageCalculatorCooldown");
        double cooldown = cdv instanceof Number ? ((Number) cdv).doubleValue() : 0;
        boolean percent = "percent".equalsIgnoreCase(String.valueOf(get(effect, "valueType")));
        Object calc = get(effect, "damageCalculator");
        if (calc != null) {
            for (Map.Entry<String, Double> d : floats(get(calc, "baseDamageRaw")).entrySet()) {
                if (d.getValue() <= 0) continue;
                String cause = d.getKey().toLowerCase(Locale.ROOT);
                parts.add(cooldown > 0 ? Part.of("damage_over_time", "cause", cause, "amount", bd(d.getValue()), "interval", bd(cooldown))
                        : Part.of("hit", "cause", cause, "amount", bd(d.getValue())));
            }
        }
        Map<String, Double> stats = new LinkedHashMap<>();
        Object es = get(effect, "entityStats");
        if (es instanceof Map) {
            for (Map.Entry<?, ?> s : ((Map<?, ?>) es).entrySet()) {
                String name = statName(s.getKey());
                if (name != null && s.getValue() instanceof Number) stats.put(name, ((Number) s.getValue()).doubleValue());
            }
        }
        stats.putAll(floats(get(effect, "unknownEntityStats")));
        for (Map.Entry<String, Double> s : stats.entrySet()) {
            String stat = s.getKey().toLowerCase(Locale.ROOT);
            String unit = percent ? "percent" : "absolute";
            parts.add(cooldown > 0 ? Part.of("regen", "stat", stat, "amount", bd(s.getValue()), "unit", unit, "interval", bd(cooldown))
                    : Part.of("instant", "stat", stat, "amount", bd(s.getValue()), "unit", unit));
        }
        modifiers(get(effect, "rawStatModifiers"), (key, mod) -> {
            if (!"max".equalsIgnoreCase(String.valueOf(get(mod, "target")))) return;
            boolean mul = "multiplicative".equalsIgnoreCase(String.valueOf(get(mod, "calculationType")));
            parts.add(Part.of("stat", "stat", key.toLowerCase(Locale.ROOT), "op", mul ? "multiply" : "add", "amount", bd(amount(mod))));
        });
        for (String field : List.of("damageResistanceValuesRaw", "outgoingDamageValuesRaw")) {
            boolean resist = field.startsWith("damageResistance");
            modifiers(get(effect, field), (key, mod) -> {
                String cause = key.toLowerCase(Locale.ROOT);
                if (!"percent".equalsIgnoreCase(String.valueOf(get(mod, "calculationType")))) {
                    parts.add(Part.of("untranslated", "field", (resist ? "DamageResistance." : "OutgoingDamage.") + key + " (" + get(mod, "calculationType") + ")"));
                    return;
                }
                parts.add(resist ? Part.of("resist", "cause", cause, "amount", bd(amount(mod)))
                        : Part.of("outgoing", "cause", cause, "multiplier", bd(1 + amount(mod))));
            });
        }
        if (Boolean.TRUE.equals(get(effect, "invulnerable"))) parts.add(Part.of("invulnerable"));
        Object ae = get(effect, "applicationEffects");
        if (ae != null) application(ae, parts);
        return new EffectDescription(parts, duration, 1.0, false);
    }

    private static void application(Object ae, List<Part> parts) {
        double speed = num(get(ae, "horizontalSpeedMultiplier"), 1);
        Object move = get(ae, "movementEffects");
        if (move != null) speed *= num(get(move, "speedMultiplier"), 1);
        if (Math.abs(speed - 1) > 1e-6) parts.add(Part.of("speed", "multiplier", bd(Math.max(0, speed))));
        double knock = num(get(ae, "knockbackMultiplier"), 1);
        if (Math.abs(knock - 1) > 1e-6) parts.add(Part.of("knockback", "multiplier", bd(Math.max(0, knock))));
        if (move != null) {
            for (String f : List.of("disableAll", "disableJump", "disableSprint", "disableCrouch")) {
                if (Boolean.TRUE.equals(get(move, f))) {
                    parts.add(Part.of("lock_movement", f.substring("disable".length()).toLowerCase(Locale.ROOT), true));
                    break;
                }
            }
        }
        Object ab = get(ae, "abilityEffects");
        if (ab != null && get(ab, "disabled") instanceof Collection) {
            List<String> actions = new ArrayList<>();
            for (Object o : (Collection<?>) get(ab, "disabled")) {
                String act = ACTIONS.get(String.valueOf(o));
                if (act != null && !actions.contains(act)) actions.add(act);
            }
            if (!actions.isEmpty()) parts.add(Part.of("disable_actions", "actions", actions));
        }
    }

    private interface ModifierSink {
        void accept(String key, Object modifier);
    }

    private static void modifiers(Object raw, ModifierSink sink) {
        if (!(raw instanceof Map)) return;
        for (Map.Entry<?, ?> e : ((Map<?, ?>) raw).entrySet()) {
            if (!(e.getValue() instanceof Object[])) continue;
            for (Object mod : (Object[]) e.getValue()) if (mod != null) sink.accept(String.valueOf(e.getKey()), mod);
        }
    }

    private static double amount(Object mod) {
        return num(get(mod, "amount"), 0);
    }

    private static String statName(Object index) {
        try {
            if (!(index instanceof Number)) return null;
            var t = com.hypixel.hytale.server.core.modules.entitystats.asset.EntityStatType.getAssetMap().getAsset(((Number) index).intValue());
            return t == null ? null : t.getId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------------------------- reflection

    /** A field's value, looked up the class hierarchy; null when there's none or it can't be read. */
    static Object get(Object o, String field) {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(field);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException e) {
                // keep looking up the hierarchy
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    private static Map<String, Double> floats(Object raw) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (raw instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) raw).entrySet()) {
                if (e.getValue() instanceof Number) out.put(String.valueOf(e.getKey()), ((Number) e.getValue()).doubleValue());
            }
        }
        return out;
    }

    private static double num(Object o, double fallback) {
        return o instanceof Number ? ((Number) o).doubleValue() : fallback;
    }

    static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros();
    }
}
