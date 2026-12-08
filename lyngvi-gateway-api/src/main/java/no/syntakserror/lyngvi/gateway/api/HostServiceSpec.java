package no.syntakserror.lyngvi.gateway.api;

/**
 * Declares that a {@link GatewayPlugin} connects to a non-HTTP service on the host machine
 * (for example MySQL, PostgreSQL or Redis) rather than a remote HTTP API.
 *
 * <p>The host core, CLI and GUI use this metadata to validate connection URLs, show friendly
 * host/port/database/username/password fields, and keep credentials strictly inside the gateway
 * container. Adding a new host service later only requires shipping another plugin that returns
 * a {@code HostServiceSpec}.
 *
 * @param urlScheme       URI scheme used in {@code <ID>_BASE_URL}, e.g. {@code mysql}
 * @param defaultPort     default TCP port on the host machine, e.g. {@code 3306}
 * @param hasDatabase     whether the connection targets a named database/schema in the URI path
 * @param hasUsername     whether authentication uses a username in addition to a password
 * @param defaultDatabase suggested database name in the UI (may be null)
 * @param defaultHostname suggested gateway hostname in the sandbox, e.g. {@code mysql.gateway.local}
 */
public record HostServiceSpec(
        String urlScheme,
        int defaultPort,
        boolean hasDatabase,
        boolean hasUsername,
        String defaultDatabase,
        String defaultHostname) {

    /** Hostname inside the gateway container that resolves to the host machine. */
    public static final String DEFAULT_HOST = "host.containers.internal";
}
