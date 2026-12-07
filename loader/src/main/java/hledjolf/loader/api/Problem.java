package hledjolf.loader.api;

/** Something wrong in an entry: a JSON Pointer into it ({@code ""} for the whole), and what. */
public record Problem(String pointer, String message) {}
