package hledjolf.events.api;

/** A registered type, for listings: {@code delivered} counts events of it delivered since start. */
public record EventTypeInfo(String type, String owner, String description, String since, long delivered) {}
