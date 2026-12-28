package commanddeck.hytale;

import com.hypixel.hytale.protocol.ItemResourceType;
import com.hypixel.hytale.server.core.asset.type.entityeffect.config.EntityEffect;
import com.hypixel.hytale.server.core.asset.type.item.config.Item;
import com.hypixel.hytale.server.core.asset.type.item.config.ItemArmor;
import com.hypixel.hytale.server.core.modules.entity.damage.ResistanceModifier;
import com.hypixel.hytale.server.core.modules.entitystats.asset.EntityStatType;
import com.hypixel.hytale.server.core.modules.entitystats.modifier.StaticModifier;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.Interaction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.RootInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.none.simple.ApplyEffectInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.server.ChangeStatBaseInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.server.DamageEntityInteraction;
import com.hypixel.hytale.server.core.modules.interaction.interaction.config.server.combat.DamageCalculator;
import hledjolf.power.ItemStats;
import hledjolf.power.api.EffectDescription;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads every installed item's stats from Hytale's registry for the power ratings, as the scale's dump reads them
 * from the asset files:
 * <ul>
 * <li><b>armor:</b> its slot, its Physical resistance (the sum of its percent modifiers) and its Health bonus;</li>
 * <li><b>damage:</b> for each of the item's interaction variables, the base damage of the last damage interaction
 * defined inside it (a backstab's or a headshot's when it has one), all causes; summed over the variables. The
 * game's random spread is left out (the middle of its range);</li>
 * <li><b>effects:</b> the effects its interaction variables apply ({@code ApplyEffect}), and Health changes
 * ({@code ChangeStat}) as instant heals.</li>
 * </ul>
 * And what the game shows it's good for at all ({@link HytaleWorth}), for the cosmetic items. Interactions point at each other by asset id; the walk reads those ids from the interactions' fields, so it
 * follows whatever kind of interaction the game or a mod uses. Runs once per start and per {@code /deck reload}.
 */
final class HytaleItemStats {
    private HytaleItemStats() {}

    /** The game's own pack: its items are vanilla. */
    static final String VANILLA_PACK = "Hytale:Hytale";

    /** Every installed item but the unknown placeholder. {@code problems} gets a line for what couldn't be read of all of them. */
    static List<ItemStats> read(java.util.function.Consumer<String> problems) {
        HytaleWorth worth = null;
        try {
            worth = new HytaleWorth();
        } catch (RuntimeException | LinkageError e) {
            problems.accept("no item can be told to be cosmetic: " + e);
        }
        Map<String, List<String>> unread = new java.util.TreeMap<>();
        int health = EntityStatType.getAssetMap().getIndex("Health");
        Map<Class<?>, List<Field>> fields = new HashMap<>();
        List<ItemStats> out = new ArrayList<>();
        for (Item it : Item.getAssetMap().getAssetMap().values()) {
            if (it == null || it == Item.UNKNOWN || it.getId() == null) continue;
            try {
                out.add(stats(it, health, fields, worth, unread));
            } catch (RuntimeException e) {
                // An item the walk can't read is rated as one without stats.
                out.add(new ItemStats(it.getId(), VANILLA_PACK.equals(Item.getAssetMap().getAssetPack(it.getId())), List.of(), false, false,
                        false, null, null, List.of(), List.of()));
            }
        }
        // The first few items are named, so the mod they come from can be found.
        unread.forEach((why, ids) -> problems.accept(ids.size() + " items can't be told to be cosmetic ("
                + String.join(", ", ids.subList(0, Math.min(5, ids.size()))) + (ids.size() > 5 ? ", ..." : "") + "): " + why));
        return out;
    }

    private static ItemStats.Worth worth(HytaleWorth w, Item it, boolean damage, boolean effects, Map<String, List<String>> unread) {
        if (w == null) return ItemStats.Worth.UNREAD;
        try {
            return w.of(it, damage, effects);
        } catch (RuntimeException | LinkageError e) {
            unread.computeIfAbsent(String.valueOf(e), k -> new ArrayList<>()).add(it.getId());
            return ItemStats.Worth.UNREAD;
        }
    }

    private static ItemStats stats(Item it, int health, Map<Class<?>, List<Field>> fields, HytaleWorth worth, Map<String, List<String>> unread) {
        String id = it.getId();
        List<String> categories = it.getCategories() == null ? List.of() : Arrays.asList(it.getCategories());
        List<String> resources = new ArrayList<>();
        ItemResourceType[] rts = it.getResourceTypes();
        if (rts != null) for (ItemResourceType r : rts) if (r != null && r.id != null) resources.add(r.id);
        double damage = 0;
        boolean anyDamage = false;
        Map<String, EffectDescription> effects = new LinkedHashMap<>();
        Map<String, String> vars = it.getInteractionVars();
        if (vars != null) {
            for (String rootId : vars.values()) {
                Walk w = new Walk(rootId, health, fields);
                RootInteraction root = rootId == null ? null : RootInteraction.getAssetMap().getAsset(rootId);
                if (root == null) continue;
                for (String iid : root.getInteractionIds()) w.visit(iid, 0);
                if (w.lastDamage != null) {
                    float[] range = new float[2];
                    w.lastDamage.computeDamageRange(1.0, range);
                    damage += (range[0] + range[1]) / 2.0;
                    anyDamage = true;
                }
                effects.putAll(w.effects);
            }
        }
        return new ItemStats(id, VANILLA_PACK.equals(Item.getAssetMap().getAssetPack(id)), categories, it.isConsumable(), it.getTool() != null,
                it.getWeapon() != null, armor(it.getArmor(), health), anyDamage ? damage : null, new ArrayList<>(effects.values()), resources,
                worth(worth, it, anyDamage, !effects.isEmpty(), unread));
    }

    static ItemStats.Armor armor(ItemArmor a, int health) {
        if (a == null) return null;
        double physical = 0, hp = 0, projectile = 0;
        // Since 1.4.6: what else it changes, named for the partial flag. Projectile resistance in percent is carried
        // apart, because the core counts only what's above iron's piece in the same slot.
        java.util.Set<String> uncounted = new java.util.TreeSet<>();
        Map<?, ResistanceModifier[]> res = a.getDamageResistanceValues();
        if (res != null) {
            for (Map.Entry<?, ResistanceModifier[]> e : res.entrySet()) {
                Object cause = e.getKey();
                String name = cause instanceof com.hypixel.hytale.server.core.modules.entity.damage.DamageCause c ? c.getId() : String.valueOf(cause);
                if (e.getValue() == null) continue;
                if (hledjolf.power.HytaleItems.PROJECTILE.equals(name + " resistance")) {
                    for (ResistanceModifier m : e.getValue()) {
                        if (m == null || m.getAmount() == 0) continue;
                        if (m.getCalculationType() == ResistanceModifier.ResistanceCalculationType.PERCENT) projectile += m.getAmount();
                        else uncounted.add(name + " resistance");
                    }
                    continue;
                }
                if (!"Physical".equals(name)) {
                    for (ResistanceModifier m : e.getValue()) if (m != null && m.getAmount() != 0) uncounted.add(name + " resistance");
                    continue;
                }
                for (ResistanceModifier m : e.getValue()) {
                    if (m != null && m.getCalculationType() == ResistanceModifier.ResistanceCalculationType.PERCENT) physical += m.getAmount();
                }
            }
        }
        var mods = a.getStatModifiers();
        StaticModifier[] h = mods == null ? null : mods.get(health);
        if (h != null) for (StaticModifier m : h) if (m != null) hp += m.getAmount();
        if (mods != null) {
            for (var e : mods.int2ObjectEntrySet()) {
                if (e.getIntKey() == health || e.getValue() == null) continue;
                boolean any = false;
                for (StaticModifier m : e.getValue()) any |= m != null && m.getAmount() != 0;
                if (!any) continue;
                EntityStatType t = EntityStatType.getAssetMap().getAsset(e.getIntKey());
                uncounted.add(t == null ? "stat " + e.getIntKey() : t.getId());
            }
        }
        return new ItemStats.Armor(a.getArmorSlot() == null ? null : a.getArmorSlot().name(), round(physical), hp, new ArrayList<>(uncounted),
            round(projectile));
    }

    /** Float resistances as the asset file has them (0.09, not 0.0900000036). */
    private static double round(double v) {
        return Math.rint(v * 1e6) / 1e6;
    }

    /** One interaction variable's tree: its damage and the effects it applies. */
    private static final class Walk {
        final String prefix;
        final int health;
        final Map<Class<?>, List<Field>> fields;
        final Set<String> seen = new java.util.HashSet<>();
        final Map<String, EffectDescription> effects = new LinkedHashMap<>();
        DamageCalculator lastDamage;

        Walk(String rootId, int health, Map<Class<?>, List<Field>> fields) {
            this.prefix = strip(rootId);
            this.health = health;
            this.fields = fields;
        }

        /** Generated ids carry a star per level of nesting; what's defined inside the variable starts with its own id. */
        static String strip(String id) {
            int i = 0;
            while (i < id.length() && id.charAt(i) == '*') i++;
            return id.substring(i);
        }

        void visit(String iid, int depth) {
            if (iid == null || depth > 24 || !seen.add(iid)) return;
            Interaction i = Interaction.getAssetMap().getAsset(iid);
            if (i == null) return;
            // The variable's damage is what's defined inside it, as the asset files say it; effects anywhere it leads.
            boolean inside = strip(iid).startsWith(prefix);
            if (inside && i instanceof DamageEntityInteraction d) {
                DamageCalculator c = d.getDamageCalculator();
                DamageEntityInteraction.AngledDamage[] angled = d.getAngledDamage();
                if (angled != null) for (DamageEntityInteraction.AngledDamage a : angled) if (a != null && a.getDamageCalculator() != null) c = a.getDamageCalculator();
                Map<String, DamageEntityInteraction.TargetedDamage> targeted = d.getTargetedDamage();
                if ((angled == null || angled.length == 0) && targeted != null) {
                    for (DamageEntityInteraction.TargetedDamage t : targeted.values()) if (t != null && t.getDamageCalculator() != null) c = t.getDamageCalculator();
                }
                if (c != null) lastDamage = c;
            }
            if (i instanceof ApplyEffectInteraction) {
                Object effectId = HytaleEffectParts.get(i, "effectId");
                EntityEffect e = effectId instanceof String s ? EntityEffect.getAssetMap().getAsset(s) : null;
                if (e != null) {
                    Object dur = HytaleEffectParts.get(i, "durationS");
                    Double seconds = dur instanceof Number n && n.doubleValue() > 0 ? n.doubleValue() : null;
                    effects.putIfAbsent((String) effectId, HytaleEffectParts.describe(e, seconds));
                }
            }
            if (i instanceof ChangeStatBaseInteraction) heal(i);
            for (String next : references(i)) visit(next, depth + 1);
        }

        /** A Health change on the user, as an instant heal. */
        private void heal(Object i) {
            Object stats = HytaleEffectParts.get(i, "entityStatAssets");
            if (!(stats instanceof Map<?, ?> m) || !(m.get("Health") instanceof Number n)) return;
            if (!"USER".equals(String.valueOf(HytaleEffectParts.get(i, "entityTarget")))) return;
            boolean percent = "percent".equalsIgnoreCase(String.valueOf(HytaleEffectParts.get(i, "valueType")));
            effects.putIfAbsent("ChangeStat:" + ((Interaction) i).getId(), new EffectDescription(List.of(EffectDescription.Part.of("instant",
                    "stat", "health", "amount", HytaleEffectParts.bd(n.doubleValue()), "unit", percent ? "percent" : "absolute")), 0.0, 1.0, false));
        }

        /** The interaction ids an interaction's fields name. */
        private List<String> references(Interaction i) {
            List<String> out = new ArrayList<>();
            for (Field f : fieldsOf(i.getClass())) {
                Object v;
                try {
                    v = f.get(i);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    continue;
                }
                collect(v, out, 0);
            }
            return out;
        }

        private void collect(Object v, List<String> out, int depth) {
            if (v == null || depth > 2) return;
            if (v instanceof String s) {
                if (Interaction.getAssetMap().getAsset(s) != null) out.add(s);
                RootInteraction r = RootInteraction.getAssetMap().getAsset(s);
                if (r != null) out.addAll(Arrays.asList(r.getInteractionIds()));
            } else if (v instanceof String[] a) {
                for (String s : a) collect(s, out, depth + 1);
            } else if (v instanceof Map<?, ?> m) {
                for (Object x : m.values()) if (x instanceof String || x instanceof String[]) collect(x, out, depth + 1);
            } else if (v instanceof Collection<?> c) {
                for (Object x : c) if (x instanceof String) collect(x, out, depth + 1);
            }
        }

        private List<Field> fieldsOf(Class<?> type) {
            return fields.computeIfAbsent(type, t -> {
                List<Field> out = new ArrayList<>();
                for (Class<?> c = t; c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        if (Modifier.isStatic(f.getModifiers()) || f.getName().equals("id")) continue;
                        Class<?> ft = f.getType();
                        if (ft != String.class && ft != String[].class && !Map.class.isAssignableFrom(ft) && !Collection.class.isAssignableFrom(ft)) continue;
                        try {
                            f.setAccessible(true);
                            out.add(f);
                        } catch (RuntimeException e) {
                            // not readable: not followed
                        }
                    }
                }
                return out;
            });
        }
    }
}
