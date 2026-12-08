package no.syntakserror.lyngvi.core.agents;

import no.syntakserror.lyngvi.core.ask.AgentContext;
import no.syntakserror.lyngvi.core.ask.AgentDescriptor;

/**
 * A container agent that is entirely its {@code agents/<id>/agent.json} (spec §6.2): the command templates,
 * the login flow and the credential files come from the descriptor, and {@code mapper} names which stream
 * mapper reads the CLI's output.
 *
 * <p>This is what {@link no.syntakserror.lyngvi.core.ask.AdapterRegistry} falls back to for an id it has no
 * class for. Before it existed, such a descriptor was dropped without a word — the agent appeared in
 * {@code agent list} (because {@code AgentService} reads the directory) but had no adapter, so the only
 * symptom was that it could not answer. An agent whose CLI prints something neither mapper understands still
 * needs a class; one that prints Claude Code's {@code stream-json} does not.
 */
public final class DeclarativeCliAdapter extends ContainerCliAdapter {

    public DeclarativeCliAdapter(AgentDescriptor descriptor, AgentContext ctx) {
        super(descriptor, ctx);
    }

    @Override
    protected StreamMapper newMapper() {
        return StreamMappers.create(descriptor.mapper(), descriptor.id());
    }
}
