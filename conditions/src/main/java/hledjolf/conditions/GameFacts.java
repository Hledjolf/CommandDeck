package hledjolf.conditions;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a game tells the library, so the shared types are answered the same way on every game. The library does the
 * comparing, the registries and the logic; a game only reports facts. Ids here are the game's own, without the
 * {@code <game>:} prefix. Every method runs on the game's thread and gives null when the game can't tell, which
 * makes the condition UNKNOWN. A subject is the id {@link #subject} gave: a player or, since 1.1, any entity.
 */
public interface GameFacts {
    /** The profile's game name, e.g. {@code hytale}. */
    String game();

    /** How many numbers a position has: 3 on Hytale, 2 on Necesse. */
    int dimensions();

    /** The shared types this game answers ({@code all}, {@code any}, {@code not} and {@code counter} need no game). */
    Set<String> answers();

    /** A loaded subject's id, from a player's name or any entity's id; null when it isn't online or loaded. */
    String subject(String nameOrId);

    /** Whether the subject is a player (since 1.1: subjects may be any entity). */
    default Boolean isPlayer(String subject) { return null; }

    /** Whether a player is connected, by name or id. */
    default Boolean online(String nameOrId) { return null; }

    /** Item id to count, over everything the subject carries. */
    default Map<String, Long> inventory(String subject) { return null; }

    /** A stat's current value, in points or as a percentage (0 to 100) of its range. */
    default Double stat(String subject, String stat, boolean percent) { return null; }

    /** The stat {@code health} means, or null when the game has none. */
    default String healthStat() { return null; }

    /** Hours, 0 to 24, in the subject's world. */
    default Double hour(String subject) { return null; }

    default Boolean night(String subject) { return null; }

    default double[] position(String subject) { return null; }

    default String world(String subject) { return null; }

    /** A named marker's position, for {@code distance}'s {@code marker:<name>}. */
    default double[] marker(String name) { return null; }

    default String weather(String subject) { return null; }

    default String zone(String subject) { return null; }

    /** The fluid the subject is in, or the empty string for none. */
    default String fluidAt(String subject) { return null; }

    /** The fluids within {@code radius} of the subject. */
    default Set<String> fluidsNear(String subject, double radius) { return null; }

    /** The entities within {@code radius} of the subject, the subject itself left out. */
    default List<Entity> entitiesNear(String subject, double radius) { return null; }

    /** The held item, or the empty string for none. */
    default String held(String subject) { return null; }

    /** What the subject wears, empty for nothing. */
    default List<String> worn(String subject) { return null; }

    // ---- since 1.1 ----------------------------------------------------------------------------------------------

    /** The player's game mode, the game's own id; null for an entity that isn't a player. */
    default String gameMode(String subject) { return null; }

    /**
     * How the subject is moving now: the shared states it's in ({@code sprinting}, {@code gliding}, {@code swimming},
     * {@code crouching}, {@code in_air}, {@code on_ground}) and the game's own, as game ids ({@code hytale:Climbing}).
     */
    default Set<String> movement(String subject) { return null; }

    /** Every movement state {@link #movement} can report, shared and the game's own; a state outside it is UNKNOWN. */
    default Set<String> movementStates() { return Set.of(); }

    /** Seconds since the subject last dealt or took combat damage; infinity if it never has. */
    default Double secondsSinceCombat(String subject) { return null; }

    /** The game's own out-of-combat delay where the subject is, in seconds. */
    default Double combatDelaySeconds(String subject) { return null; }

    default Boolean alive(String subject) { return null; }

    /** Since conditions 1.4: the game won't let this entity be damaged. Null when it can't say. */
    default Boolean invulnerable(String subject) { return null; }

    /** Since conditions 1.4: the NPC's own attitude toward the other entity is hostile. Null when it can't say. */
    default Boolean hostileToward(String npc, String other) { return null; }

    /** Since conditions 1.4: players may hurt each other in this world. Null when it can't say. */
    default Boolean pvp(String world) { return null; }

    /** Players on the server, or in that world. */
    default Long playersOnline(String world) { return null; }

    /** The game's own permission check; null for an entity that isn't a player. */
    default Boolean hasPermission(String subject, String permission) { return null; }

    /** The light where the subject stands, in percent of the game's brightest: {@code any}, {@code sky} or {@code block}. */
    default Double light(String subject, String kind) { return null; }

    /**
     * An entity: its id (as owner sources get it), its kind (the game's own id for what it is: a Hytale NPC role, or
     * {@code Player}), and the {@code entity_tag} entries the game itself knows it belongs to ({@code core:hostile}).
     */
    record Entity(String id, String kind, Set<String> tags) {}

    // ---- since 1.2: blocks and positions (blocks.md) -----------------------------------------------------------

    /**
     * A placed block: its type as a full game id ({@code hytale:Rock_Stone}, or a mod's own namespace), its state
     * (a game id, or null for none), and its rotation in degrees (0, 90, 180, 270; an axis the game doesn't store
     * is ignored: see {@link #rotationAxes()}).
     */
    record Block(String id, String state, int yaw, int pitch, int roll, boolean filler) {
        /** {@code filler}: one of the extra cells of a block bigger than one (a door's upper half), not its origin. */
        public Block(String id, String state, int yaw, int pitch, int roll) {
            this(id, state, yaw, pitch, roll, false);
        }
    }

    /**
     * Whether the caller is on the named world's own thread, where blocks can be read; null when the game can't tell
     * (or reads blocks from any thread). Lets a block that can't be read say why (since 1.4.1).
     */
    default Boolean onWorldThread(String world) { return null; }

    /** The block at a position, or null when its section isn't loaded (never loading it). Nothing there is the game's empty id. */
    default Block blockAt(String world, int x, int y, int z) { return null; }

    /** The rotation axes the game stores: a subset of {@code yaw}, {@code pitch}, {@code roll}. */
    default Set<String> rotationAxes() { return Set.of("yaw"); }

    /** +1 when turning a yaw of 90 takes +x toward +z, -1 when toward -z (the profile says which). */
    default int yawSense() { return 1; }

    /** A section's side, in blocks (32 on Hytale). */
    default int sectionSize() { return 32; }

    /** The lowest and highest block y a world holds. */
    default int minY() { return 0; }

    default int maxY() { return 319; }

    /** The section's change counter, or null when it isn't loaded. It moves whenever a block in it changes. */
    default Long sectionCounter(String world, int sx, int sy, int sz) { return null; }

    /**
     * The block types a section holds, when the game can tell cheaply (a palette); null when it can't. Lets the
     * block index skip a section without reading it.
     */
    default Set<String> sectionTypes(String world, int sx, int sy, int sz) { return null; }

    /** The ids of the players in a world (for near watches). */
    default List<String> playersIn(String world) { return null; }

    /** The loaded worlds. */
    default List<String> worlds() { return List.of(); }

    /** The entities within {@code radius} of a point, players included (for {@code entities} watches and witnesses). */
    default List<Entity> entitiesNearPoint(String world, double x, double y, double z, double radius) { return null; }

    /** Hours, 0 to 24, in a world (for a position subject). */
    default Double hourIn(String world) { return null; }

    default Boolean nightIn(String world) { return null; }

    default String weatherAt(String world, double x, double y, double z) { return null; }

    default String zoneAt(String world, double x, double y, double z) { return null; }

    /** The fluid at a point, or the empty string for none. */
    default String fluidAtPoint(String world, double x, double y, double z) { return null; }

    default Set<String> fluidsNearPoint(String world, double x, double y, double z, double radius) { return null; }

    default Double lightAt(String world, double x, double y, double z, String kind) { return null; }

    /** The largest {@code near} radius with a selector (blocks.md: 32; the profile may lower it). */
    default int maxSelectorRadius() { return 32; }
}
