package hledjolf.events.api;

/**
 * An event type: {@code <namespace>.<name>}, lower case; its owner (the registering mod's id); JSON Schema text for
 * its payload (the subset the conditions library uses); a description for people; and the version it's since.
 */
public record EventTypeRegistration(String type, String owner, String schema, String description, String since) {}
