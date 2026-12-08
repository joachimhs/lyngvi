package no.syntakserror.lyngvi.core.contract;

import no.syntakserror.lyngvi.gateway.api.HostServiceSpec;

/**
 * One plugin type the gateway can serve: a built-in ({@code http}, {@code mysql}) or a jar in
 * {@code gateway/plugins/}. {@code error} is set for a jar that cannot be loaded; {@code hostService}
 * is non-null when the plugin connects to a non-HTTP service on the host machine.
 */
public record GatewayPluginInfo(String type, String label, String allowlistLabel, int apiVersion, String source,
                                String error, HostServiceSpec hostService) {

    public GatewayPluginInfo(String type, String label, String allowlistLabel, int apiVersion, String source, String error) {
        this(type, label, allowlistLabel, apiVersion, source, error, null);
    }

    public boolean isHostService() {
        return hostService != null;
    }
}
