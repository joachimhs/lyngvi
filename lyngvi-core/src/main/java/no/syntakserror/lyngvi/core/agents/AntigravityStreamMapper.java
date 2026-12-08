package no.syntakserror.lyngvi.core.agents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import no.syntakserror.lyngvi.core.ask.AgentEvent;

/**
 * Antigravity {@code --output-format stream-json} → events. Written against the output of a real turn
 * (CLI 1.5.17, 2026-11-29), not against another agent's format: this one shares nothing with Claude Code's
 * but the fact that it is one JSON object per line.
 *
 * <p>Every line is {@code {"event": "<name>", "<name>": {…}}} — the payload sits under a key named after
 * the event:
 *
 * <ul>
 *   <li>{@code init} → {@code start}. The conversation id is on the envelope, not in the payload, and no
 *       model is named anywhere in it.</li>
 *   <li>{@code step_update} with {@code step_type: "agent_response"} → {@code text}, one
 *       {@code text_delta} at a time. Both the {@code ACTIVE} and the {@code DONE} update carry one.</li>
 *   <li>{@code step_update} with {@code step_type: "tool"} → {@code tool_start} on {@code ACTIVE} and
 *       {@code tool_end} on {@code DONE}, with the result in {@code tool_info.output}. There is no tool
 *       id in this format, so {@code step_index} is the one, which is what pairs the two halves.</li>
 *   <li>{@code result} → {@code usage} then {@code done}; {@code status} is {@code SUCCESS} or an error.</li>
 * </ul>
 *
 * <p>Two things are deliberate. Usage is taken from {@code result} and not accumulated over the per-step
 * figures: both carry the same shape, and on the one-step turn this was written from they are identical, so
 * adding them up would double the only case that can be checked. And {@code result.response} holds the whole
 * answer again — it is emitted only when no delta arrived, so an ordinary turn is not printed twice.
 */
final class AntigravityStreamMapper implements StreamMapper {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String agentId;
    private boolean done;
    private boolean sawEvent;
    private boolean sawText;
    private long toolDurationMs;

    AntigravityStreamMapper(String agentId) {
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
        String event = n.path("event").asText("");
        JsonNode body = n.path(event);
        switch (event) {
            case "init" -> out.add(AgentEvent.start(agentId, n.path("conversation_id").asText(null), null));
            case "step_update" -> step(body, out);
            case "result" -> result(body, out);
            default -> { }
        }
        return out;
    }

    private void step(JsonNode step, List<AgentEvent> out) {
        String type = step.path("step_type").asText("");
        boolean active = step.path("state").asText("").equals("ACTIVE");
        if (type.equals("agent_response")) {
            String delta = step.path("text_delta").asText("");
            if (!delta.isEmpty()) {
                sawText = true;
                out.add(AgentEvent.text(delta));
            }
        } else if (type.equals("tool")) {
            String id = step.path("step_index").asText("");
            JsonNode info = step.path("tool_info");
            if (active) {
                out.add(AgentEvent.toolStart(id, step.path("tool_name").asText(""), info.path("parameters").toString()));
            } else {
                if (step.hasNonNull("duration_seconds")) {
                    long ms = Math.round(step.path("duration_seconds").asDouble(0) * 1000.0);
                    if (ms > 0) toolDurationMs += ms;
                }
                out.add(AgentEvent.toolEnd(id, info.path("output").asText(""), false));
            }
        }
    }

    private void result(JsonNode result, List<AgentEvent> out) {
        JsonNode u = result.path("usage");
        Long durationMs = null;
        if (result.hasNonNull("duration_seconds")) {
            long totalMs = Math.round(result.path("duration_seconds").asDouble(0) * 1000.0);
            if (totalMs > 0) {
                long modelMs = totalMs - toolDurationMs;
                durationMs = modelMs > 0 ? modelMs : totalMs;
            }
        }
        out.add(AgentEvent.usage(u.path("input_tokens").asLong(0), u.path("output_tokens").asLong(0),
                u.path("cache_read_tokens").asLong(0), 0, null, null, null, durationMs));
        String status = result.path("status").asText("SUCCESS");
        if (status.equals("SUCCESS")) {
            // The whole answer is here as well; it stands in only when the deltas did not arrive.
            if (!sawText && !result.path("response").asText("").isEmpty()) {
                out.add(AgentEvent.text(result.path("response").asText()));
            }
            out.add(AgentEvent.done("end_turn"));
        } else {
            String message = result.hasNonNull("error") ? result.path("error").asText() : status;
            out.add(AgentEvent.error(status, message));
            out.add(AgentEvent.done("error"));
        }
        done = true;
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
        // This CLI says what went wrong on stderr, in prose and then as AGY_ERROR json; the prose is the
        // useful half, and without it an exit code is all the human gets.
        String msg = exitCode == 0 && !sawEvent
                ? agentId + " exited 0 without printing a single event — print mode may need the prompt as the"
                        + " value of -p, and prints nothing at all when it is left bare"
                : agentId + " ended with exit code " + exitCode + " without a result";
        if (stderr != null && !stderr.isBlank()) msg += ": " + stderr.strip();
        return List.of(AgentEvent.error("AGENT_EXIT", msg), AgentEvent.done("error"));
    }
}
