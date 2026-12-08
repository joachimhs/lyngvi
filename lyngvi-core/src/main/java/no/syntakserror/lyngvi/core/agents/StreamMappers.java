package no.syntakserror.lyngvi.core.agents;

import java.util.List;
import java.util.Map;
import no.syntakserror.lyngvi.core.api.ErrorCode;
import no.syntakserror.lyngvi.core.api.SandboxException;

/**
 * The stream mappers an {@code agent.json} can name in its {@code mapper} field, so that a CLI whose output
 * already looks like one Lyngvi reads needs no adapter class of its own (spec §6.2).
 *
 * <p>A name rather than a class name on purpose: {@code agent.json} is configuration a human edits and a
 * sandbox ships, so it must not be able to reach arbitrary code.
 */
public final class StreamMappers {

    /** The default for an agent that names none: the format Claude Code's {@code --output-format stream-json} prints. */
    public static final String CLAUDE_STREAM_JSON = "claude-stream-json";

    public static final String OPENCODE_JSON = "opencode-json";

    /** Antigravity's own {@code --output-format stream-json}: one {@code {"event": …}} envelope per line. */
    public static final String ANTIGRAVITY_STREAM_JSON = "antigravity-stream-json";

    private StreamMappers() {}

    public static List<String> names() {
        return List.of(CLAUDE_STREAM_JSON, OPENCODE_JSON, ANTIGRAVITY_STREAM_JSON);
    }

    /**
     * The mapper {@code name} stands for, for {@code agentId}.
     *
     * @throws SandboxException when the name is not one of {@link #names()} — a typo in {@code agent.json}
     *                          should be a readable error at startup, not an agent that answers nothing
     */
    public static StreamMapper create(String name, String agentId) {
        String n = name == null || name.isBlank() ? CLAUDE_STREAM_JSON : name;
        return switch (n) {
            case CLAUDE_STREAM_JSON -> new ClaudeStreamMapper(agentId);
            case OPENCODE_JSON -> new OpenCodeStreamMapper(agentId);
            case ANTIGRAVITY_STREAM_JSON -> new AntigravityStreamMapper(agentId);
            default -> throw new SandboxException(ErrorCode.VALIDATION_FAILED,
                    "Unknown mapper '" + n + "' for agent '" + agentId + "' (known: " + String.join(", ", names()) + ")",
                    Map.of("agent", agentId, "mapper", n));
        };
    }
}
