package no.syntakserror.lyngvi.core.agents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import no.syntakserror.lyngvi.core.ask.AgentEvent;

/**
 * Claude Code {@code --output-format stream-json} → events (spec §6.3).
 * Written for the version pinned in {@code agents/claude-code/agent.json}; verify on upgrade.
 *
 * <ul>
 *   <li>{@code system/init} → {@code start} (session id, model)</li>
 *   <li>{@code assistant} content blocks: {@code thinking} → {@code reasoning}, {@code text} → {@code text}, {@code tool_use} → {@code tool_start}</li>
 *   <li>{@code user} content {@code tool_result} → {@code tool_end}</li>
 *   <li>{@code result} → {@code usage} then {@code done} ({@code error} first when {@code is_error})</li>
 * </ul>
 */
final class ClaudeStreamMapper implements StreamMapper {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final String agentId;
    private boolean done;
    private boolean sawEvent;
    private String sessionId;

    ClaudeStreamMapper(String agentId) {
        this.agentId = agentId;
    }

    @Override
    public List<AgentEvent> map(String line) {
        List<AgentEvent> out = new ArrayList<>();
        if (line == null || !line.stripLeading().startsWith("{")) return out;
        JsonNode n;
        try {
            n = JSON.readTree(line);
        } catch (Exception e) {
            return out;
        }
        sawEvent = true;
        String type = n.path("type").asText("");
        switch (type) {
            case "system" -> {
                if (n.path("subtype").asText("").equals("init")) {
                    sessionId = n.path("session_id").asText(null);
                    out.add(AgentEvent.start(agentId, sessionId, n.path("model").asText(null)));
                }
            }
            case "assistant" -> {
                for (JsonNode block : n.path("message").path("content")) {
                    switch (block.path("type").asText("")) {
                        case "text" -> {
                            // An empty text block before tool calls carries nothing to show.
                            String text = block.path("text").asText("");
                            if (!text.isBlank()) out.add(AgentEvent.text(text));
                        }
                        case "thinking" -> {
                            // Redacted or summarised thinking arrives as an empty block with only a signature: nothing to show.
                            String thinking = block.path("thinking").asText("");
                            if (!thinking.isBlank()) out.add(AgentEvent.reasoning(thinking));
                        }
                        case "tool_use" -> out.add(AgentEvent.toolStart(block.path("id").asText(""), block.path("name").asText(""), block.path("input").toString()));
                        default -> { }
                    }
                }
            }
            case "user" -> {
                for (JsonNode block : n.path("message").path("content")) {
                    if (block.path("type").asText("").equals("tool_result")) {
                        out.add(AgentEvent.toolEnd(block.path("tool_use_id").asText(""), contentText(block.path("content")), block.path("is_error").asBoolean(false)));
                    }
                }
            }
            case "result" -> {
                JsonNode u = n.path("usage");
                Long durationMs = positiveLong(n, "duration_api_ms");
                if (durationMs == null) durationMs = positiveLong(n, "duration_ms");
                out.add(AgentEvent.usage(u.path("input_tokens").asLong(0), u.path("output_tokens").asLong(0),
                        u.path("cache_read_input_tokens").asLong(0), u.path("cache_creation_input_tokens").asLong(0),
                        n.hasNonNull("total_cost_usd") ? n.path("total_cost_usd").asDouble() : null, null, null, durationMs));
                String subtype = n.path("subtype").asText("success");
                if (n.path("is_error").asBoolean(false) || !subtype.equals("success")) {
                    out.add(AgentEvent.error(subtype, n.hasNonNull("result") ? n.path("result").asText() : subtype.replace('_', ' ')));
                    out.add(AgentEvent.done(subtype.contains("max_turns") ? "max_turns" : "error"));
                } else {
                    out.add(AgentEvent.done("end_turn"));
                }
                done = true;
            }
            default -> { }
        }
        return out;
    }

    private static Long positiveLong(JsonNode n, String field) {
        if (!n.hasNonNull(field)) return null;
        long v = n.path(field).asLong(0);
        return v > 0 ? v : null;
    }

    static String contentText(JsonNode content) {
        if (content.isTextual()) return content.asText();
        StringBuilder sb = new StringBuilder();
        for (JsonNode part : content) {
            if (part.path("type").asText("").equals("text")) sb.append(part.path("text").asText(""));
        }
        return sb.toString();
    }

    @Override
    public List<AgentEvent> finish(int exitCode, boolean cancelled) {
        return finish(exitCode, cancelled, null);
    }

    @Override
    public List<AgentEvent> finish(int exitCode, boolean cancelled, String stderr) {
        if (done) return List.of();
        done = true;
        if (cancelled) return List.of(AgentEvent.done("cancelled"));
        // Exiting 0 having printed not one line is its own failure, and worth saying so: it is how a CLI that
        // will not run without a terminal ends, and how Antigravity ends when it soft-denies an action it could
        // not get approved. Reported as 'ended without a result' it reads like an answer that was simply empty.
        String msg = exitCode == 0 && !sawEvent
                ? agentId + " exited 0 without printing a single event — it may need a terminal to run"
                        + " non-interactively, or it declined an action it could not get approved"
                : agentId + " ended with exit code " + exitCode + " without a result";
        if (stderr != null && !stderr.isBlank()) msg += ": " + stderr.strip();
        return List.of(AgentEvent.error("AGENT_EXIT", msg), AgentEvent.done("error"));
    }
}
