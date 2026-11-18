package hledjolf.work.api;

/**
 * What a job is and where it runs.
 *
 * @param owner the submitting mod's id, in the game's form ({@code Group:Name} on Hytale)
 * @param name for people, in {@code /deck work} and logs
 * @param world the world the job reads, or null for a job that touches no world (it runs with the default world)
 * @param player the player the job is done for, or null; the job is cancelled when they leave (Hytale: their UUID)
 */
public record JobSpec(String owner, String name, Priority priority, String world, String player) {}
