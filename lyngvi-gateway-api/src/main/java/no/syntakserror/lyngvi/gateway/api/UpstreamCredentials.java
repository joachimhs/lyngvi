package no.syntakserror.lyngvi.gateway.api;

/**
 * Connection target and credentials handed only to non-HTTP host-service plugins (where
 * {@link GatewayPlugin#hostService()} is non-null) so they can open their own upstream connection
 * from inside the gateway container.
 *
 * <p>Credentials never leave the gateway container and must never be echoed into responses or logs.
 */
public record UpstreamCredentials(String baseUrl, String username, String password) {}
