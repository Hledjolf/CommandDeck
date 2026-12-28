package hledjolf.conditions;

import hledjolf.conditions.api.Answer;
import hledjolf.conditions.api.Evaluation;

import java.util.function.Function;

/**
 * Since conditions 1.4: {@code allied}, {@code hostile} and {@code noncombatant}, from the relation sources mods
 * register and the game's own facts. Each is answered in the order the conditions contract gives, and the first answer
 * that isn't UNKNOWN stands. Both entities have been resolved by the caller.
 */
final class Relations {
    /**
     * Answered on every game: relation sources and whether the entities are players can always speak, so a game that
     * can't read attitudes or protection answers UNKNOWN for those cases only.
     */
    static final java.util.Set<String> TYPES = java.util.Set.of("allied", "hostile", "noncombatant");

    private final Library lib;
    private final GameFacts facts;

    Relations(Library lib, GameFacts facts) {
        this.lib = lib;
        this.facts = facts;
    }

    Evaluation allied(String a, String b, String at) {
        if (a.equals(b)) return Evaluation.of(true);
        Boolean pa = facts.isPlayer(a), pb = facts.isPlayer(b);
        // A noncombatant and a player are allies: questgivers are on every player's side.
        if (Boolean.TRUE.equals(pb) && noncombatant(a) == Answer.TRUE) return Evaluation.of(true);
        if (Boolean.TRUE.equals(pa) && noncombatant(b) == Answer.TRUE) return Evaluation.of(true);
        Answer s = ask(r -> r.allied(a, b), "allied");
        if (s != Answer.UNKNOWN) return Evaluation.of(s == Answer.TRUE);
        if (pa == null || pb == null) return Evaluation.unknown(at + ": can't tell whether they're players");
        if (pa && pb) return Evaluation.of(true);
        if (pa || pb) return Evaluation.of(false);
        return Evaluation.unknown(at + ": nothing says whether two NPCs are allies");
    }

    Evaluation hostile(String a, String b, String at) {
        if (a.equals(b)) return Evaluation.of(false);
        if (noncombatant(a) == Answer.TRUE || noncombatant(b) == Answer.TRUE) return Evaluation.of(false);
        Answer s = ask(r -> r.hostile(a, b), "hostile");
        if (s != Answer.UNKNOWN) return Evaluation.of(s == Answer.TRUE);
        Boolean pa = facts.isPlayer(a), pb = facts.isPlayer(b);
        if (pa == null || pb == null) return Evaluation.unknown(at + ": can't tell whether they're players");
        if (pa && pb) {
            String w = facts.world(a);
            Boolean pvp = w == null || !w.equals(facts.world(b)) ? null : facts.pvp(w);
            return pvp == null ? Evaluation.unknown(at + ": can't tell whether that world allows PvP") : Evaluation.of(pvp);
        }
        // An NPC's attitude decides, whichever side it's on: the subject's when both are NPCs.
        String npc = pa ? b : a, other = pa ? a : b;
        Boolean h = facts.hostileToward(npc, other);
        return h == null ? Evaluation.unknown(at + ": " + facts.game() + " doesn't say how that NPC feels about the other") : Evaluation.of(h);
    }

    Evaluation noncombatant(String e, String at) {
        Answer n = noncombatant(e);
        return n == Answer.UNKNOWN ? Evaluation.unknown(at + ": can't tell whether the game protects it, and no mod says it's essential") : Evaluation.of(n == Answer.TRUE);
    }

    /**
     * FALSE for a player; TRUE when a source marks it essential or the game won't let it be damaged; FALSE when either
     * of them says no and neither says yes; otherwise UNKNOWN.
     */
    Answer noncombatant(String e) {
        Boolean player = facts.isPlayer(e);
        if (Boolean.TRUE.equals(player)) return Answer.FALSE;
        Answer s = ask(r -> r.essential(e), "essential");
        if (s == Answer.TRUE) return Answer.TRUE;
        Boolean safe = player == null ? null : facts.invulnerable(e);
        if (Boolean.TRUE.equals(safe)) return Answer.TRUE;
        if (s == Answer.FALSE || Boolean.FALSE.equals(safe)) return Answer.FALSE;
        return Answer.UNKNOWN;
    }

    private Answer ask(Function<hledjolf.conditions.api.RelationSource, Answer> q, String what) {
        return lib.askRelations(q, what);
    }
}
