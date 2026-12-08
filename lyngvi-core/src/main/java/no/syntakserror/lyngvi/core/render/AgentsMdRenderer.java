package no.syntakserror.lyngvi.core.render;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import no.syntakserror.lyngvi.core.api.ErrorCode;
import no.syntakserror.lyngvi.core.api.SandboxException;
import no.syntakserror.lyngvi.core.ask.AgentDescriptor;
import no.syntakserror.lyngvi.gateway.api.Instance;
import no.syntakserror.lyngvi.gateway.api.Manifest;

/** {@code AGENTS.md} = template + gateway section + toolchain notes + profile pack additions + agent additions. */
final class AgentsMdRenderer {

    private AgentsMdRenderer() {}

    /** Every enabled agent's section: the sandbox's own copy, for the human to read. */
    static String render(RenderInputs in) {
        return render(in, null);
    }

    /**
     * With {@code agentId} set, only that agent's section is included — which is what a session is given.
     *
     * <p>The shared file addresses each enabled agent in turn, so an agent reading it is told it is the
     * other two as well («You are Claude Code…», «You are OpenCode…»). That is wrong for every agent, and
     * for one of them it is fatal: with those sections present, Antigravity's backend refuses the turn with
     * RESOURCE_EXHAUSTED, and removing them is the difference between an answer and a refusal.
     */
    static String render(RenderInputs in, String agentId) {
        String template = InPlace.read(in.paths().agentsMdTemplate());
        String out = template.replace("{{GATEWAY_SECTION}}", gatewaySection(in.manifest(), in.profile().gateway().allowWrite()));
        out = replaceSection(out, "{{TOOLCHAIN_SECTION}}", toolchainSection(in));
        out = replaceSection(out, "{{PROFILE_SECTION}}", concat(in.config().profilePack().resolve("AGENTS.md.d")));
        StringBuilder agentSections = new StringBuilder();
        for (AgentDescriptor a : in.agents()) {
            if (agentId != null && !a.id().equals(agentId)) continue;
            agentSections.append(concat(a.dir().resolve("AGENTS.d")));
        }
        out = replaceSection(out, "{{AGENT_SECTION}}", agentSections.toString());
        return out.stripTrailing() + "\n";
    }

    /** The note of every toolchain fragment in the image that ships one ({@code image/fragments/<name>.md}), in image order. */
    static String toolchainSection(RenderInputs in) {
        StringBuilder sb = new StringBuilder();
        for (String t : ContainerfileRenderer.imageToolchains(in)) {
            Path note = in.paths().imageFragmentNote(t);
            if (Files.isRegularFile(note)) sb.append(InPlace.read(note).stripTrailing()).append("\n\n");
        }
        return sb.toString();
    }

    private static String replaceSection(String text, String token, String content) {
        if (content.isBlank()) {
            return text.replace("\n" + token + "\n", "").replace(token, "");
        }
        return text.replace(token, content.stripTrailing());
    }

    static String gatewaySection(Manifest manifest) {
        return gatewaySection(manifest, java.util.List.of());
    }

    static String gatewaySection(Manifest manifest, java.util.List<String> allowWrite) {
        if (manifest.instances().isEmpty()) {
            return "No internal systems are configured in this sandbox.";
        }
        boolean anyWrite = manifest.instances().stream().anyMatch(i -> i.canWrite() && allowWrite.contains(i.id()));
        StringBuilder sb = new StringBuilder();
        sb.append(anyWrite
                ? "The gateway gives access to the systems below (read-only unless marked read/write). Use the direct URL or the\n"
                : "The gateway gives read-only access to the systems below. Use the direct URL or the\n")
          .append("environment variable; the gateway adds authentication. Only allowlisted resources\n")
          .append("are available: a 403 means the human must allow the item first.\n\n");
        for (Instance i : manifest.instances()) {
            boolean write = i.canWrite() && allowWrite.contains(i.id());
            sb.append("- **").append(i.label()).append("** (`").append(i.id()).append("`): http://")
              .append(i.hostname()).append(" or `$").append(i.urlEnvName()).append("`");
            if ("mysql".equals(i.plugin())) {
                sb.append(" — MySQL HTTP API (`GET /tables`, `GET /tables/{table}`, `GET /tables/{table}/rows`, `GET /query?sql=SELECT+...`");
                if (write) sb.append(", `POST /execute` [read/write]");
                sb.append(")");
            } else if (write) {
                sb.append(" (read/write)");
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /** All {@code *.md} files in a directory, sorted by name, joined with blank lines; empty when absent. */
    static String concat(Path dir) {
        if (!Files.isDirectory(dir)) return "";
        try (Stream<Path> files = Files.list(dir)) {
            StringBuilder sb = new StringBuilder();
            files.filter(p -> p.getFileName().toString().endsWith(".md")).sorted().forEach(p -> {
                sb.append(InPlace.read(p).stripTrailing()).append("\n\n");
            });
            return sb.toString();
        } catch (IOException e) {
            throw new SandboxException(ErrorCode.INTERNAL, "Cannot list " + dir + ": " + e.getMessage(), e);
        }
    }
}
