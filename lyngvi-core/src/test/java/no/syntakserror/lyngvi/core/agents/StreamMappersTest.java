package no.syntakserror.lyngvi.core.agents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import no.syntakserror.lyngvi.core.ask.AgentEvent;
import org.junit.jupiter.api.Test;

class StreamMappersTest {

    private static List<AgentEvent> map(StreamMapper mapper, String fixture) throws Exception {
        List<AgentEvent> out = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of("src/test/resources/fixtures/" + fixture))) {
            out.addAll(mapper.map(line));
        }
        out.addAll(mapper.finish(0, false));
        return out;
    }

    @Test
    void claudeStreamJsonMapsToTheEventContract() throws Exception {
        List<AgentEvent> events = map(new ClaudeStreamMapper("claude-code"), "claude-code/turn.jsonl");

        assertThat(events).extracting(AgentEvent::type).containsExactly(
                "start", "reasoning", "text", "tool_start", "tool_end", "tool_start", "tool_end", "text", "usage", "done");
        AgentEvent.Start start = (AgentEvent.Start) events.get(0);
        assertThat(start.agent()).isEqualTo("claude-code");
        assertThat(start.agentSessionId()).isEqualTo("3f2b1c9e-0000-4000-8000-000000000001");
        assertThat(start.model()).isEqualTo("claude-sonnet-4-5-20250929");
        assertThat(((AgentEvent.Reasoning) events.get(1)).delta()).isEqualTo("The user wants a file.");
        assertThat(((AgentEvent.Text) events.get(2)).delta()).isEqualTo("I'll create the file.");
        AgentEvent.ToolStart tool = (AgentEvent.ToolStart) events.get(3);
        assertThat(tool.id()).isEqualTo("toolu_01");
        assertThat(tool.name()).isEqualTo("Write");
        assertThat(tool.input()).contains("\"file_path\":\"/work/api/NEW.md\"");
        AgentEvent.ToolEnd end = (AgentEvent.ToolEnd) events.get(4);
        assertThat(end.output()).isEqualTo("File created successfully at: /work/api/NEW.md");
        assertThat(end.isError()).isFalse();
        AgentEvent.ToolEnd failed = (AgentEvent.ToolEnd) events.get(6);
        assertThat(failed.output()).isEqualTo("cat: /nope: No such file");
        assertThat(failed.isError()).isTrue();
        AgentEvent.Usage usage = (AgentEvent.Usage) events.get(8);
        assertThat(usage.input()).isEqualTo(120);
        assertThat(usage.output()).isEqualTo(80);
        assertThat(usage.cacheRead()).isEqualTo(500);
        assertThat(usage.cacheWrite()).isEqualTo(10);
        assertThat(usage.costUsd()).isEqualTo(0.0123);
        assertThat(usage.durationMs()).isEqualTo(4000L);
        assertThat(((AgentEvent.Done) events.get(9)).stopReason()).isEqualTo("end_turn");
    }

    @Test
    void claudeErrorResultsMapToErrorAndDone() throws Exception {
        List<AgentEvent> events = map(new ClaudeStreamMapper("claude-code"), "claude-code/error.jsonl");

        assertThat(events).extracting(AgentEvent::type).containsExactly("start", "usage", "error", "done");
        assertThat(((AgentEvent.Error) events.get(2)).code()).isEqualTo("error_max_turns");
        assertThat(((AgentEvent.Done) events.get(3)).stopReason()).isEqualTo("max_turns");
    }

    @Test
    void claudeIgnoresNoiseAndSynthesisesDoneWhenTheProcessEndsWithoutResult() {
        ClaudeStreamMapper m = new ClaudeStreamMapper("claude-code");

        assertThat(m.map("Warning: something on stderr-ish stdout")).isEmpty();
        assertThat(m.map("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\"}}")).isEmpty();
        List<AgentEvent> end = m.finish(1, false);
        assertThat(end).extracting(AgentEvent::type).containsExactly("error", "done");
        assertThat(((AgentEvent.Done) end.get(1)).stopReason()).isEqualTo("error");
        assertThat(new ClaudeStreamMapper("claude-code").finish(0, true)).extracting(AgentEvent::type).containsExactly("done");
    }

    @Test
    void opencodeEventsMapToTheEventContract() throws Exception {
        List<AgentEvent> events = map(new OpenCodeStreamMapper("opencode"), "opencode/turn.jsonl");

        assertThat(events).extracting(AgentEvent::type).containsExactly("start", "text", "tool_start", "tool_end", "text", "usage", "done");
        assertThat(((AgentEvent.Start) events.get(0)).agentSessionId()).isEqualTo("ses_01HZX");
        assertThat(((AgentEvent.ToolStart) events.get(2)).name()).isEqualTo("bash");
        assertThat(((AgentEvent.ToolStart) events.get(2)).id()).isEqualTo("call_1");
        assertThat(((AgentEvent.ToolEnd) events.get(3)).output()).isEqualTo("README.md");
        AgentEvent.Usage usage = (AgentEvent.Usage) events.get(5);
        assertThat(usage.input()).isEqualTo(50);
        assertThat(usage.cacheRead()).isEqualTo(5);
        assertThat(usage.costUsd()).isEqualTo(0.002);
    }

    /**
     * The shape {@code opencode run --format json} really prints (1.18.29): one line per finished part, no session
     * or message line. A step that goes straight to its tool calls still prints its text part, empty — and that
     * must not become an empty section in the transcript.
     */
    @Test
    void opencodeRunFormatJsonSkipsTheEmptyTextPartOfAToolOnlyStep() throws Exception {
        List<AgentEvent> events = map(new OpenCodeStreamMapper("opencode"), "opencode/run-format-json.jsonl");

        assertThat(events).extracting(AgentEvent::type).containsExactly(
                "start", "text", "tool_start", "tool_end", "tool_start", "tool_end", "usage", "text", "done");
        assertThat(((AgentEvent.Start) events.get(0)).agentSessionId()).isEqualTo("ses_01HZY");
        assertThat(((AgentEvent.Text) events.get(1)).delta()).isEqualTo("Let me look at the tests.");
        assertThat(((AgentEvent.ToolStart) events.get(4)).name()).isEqualTo("read");
        AgentEvent.ToolEnd failed = (AgentEvent.ToolEnd) events.get(5);
        assertThat(failed.output()).isEqualTo("File not found: /nope");
        assertThat(failed.isError()).isTrue();
        AgentEvent.Usage usage = (AgentEvent.Usage) events.get(6);
        assertThat(usage.input()).isEqualTo(50);
        assertThat(usage.output()).isEqualTo(30);
        assertThat(usage.cacheRead()).isEqualTo(5);
        assertThat(usage.costUsd()).isEqualTo(0.002);
        assertThat(usage.durationMs()).isEqualTo(1200L);
        assertThat(((AgentEvent.Text) events.get(7)).delta()).isEqualTo("Done.");
        assertThat(((AgentEvent.Done) events.getLast()).stopReason()).isEqualTo("end_turn");
    }

    @Test
    void opencodeToleratesFlatShapes() {
        OpenCodeStreamMapper m = new OpenCodeStreamMapper("opencode");

        assertThat(m.map("{\"type\":\"text\",\"text\":\"plain\"}")).extracting(AgentEvent::type).containsExactly("text");
        assertThat(m.map("{\"type\":\"text\",\"text\":\"  \"}")).isEmpty();
        assertThat(m.map("{\"type\":\"error\",\"message\":\"boom\"}")).extracting(AgentEvent::type).containsExactly("error", "done");
        assertThat(m.map("garbage")).isEmpty();
    }

    @Test
    void opencodeStructuredErrorMapsToErrorAndDoneAndPreventsAgentExit() {
        OpenCodeStreamMapper m = new OpenCodeStreamMapper("opencode");
        String line = "{\"type\":\"error\",\"timestamp\":1773090724838,\"sessionID\":\"ses_01\",\"error\":{\"name\":\"ProviderModelNotFoundError\",\"data\":{\"message\":\"Model not found: qwen/qwen3.8-flash\",\"provider\":\"qwen\",\"model\":\"qwen3.8-flash\"}}}";
        List<AgentEvent> events = m.map(line);
        assertThat(events).extracting(AgentEvent::type).containsExactly("error", "done");
        AgentEvent.Error err = (AgentEvent.Error) events.get(0);
        assertThat(err.code()).isEqualTo("ProviderModelNotFoundError");
        assertThat(err.message()).isEqualTo("Model not found: qwen/qwen3.8-flash");
        assertThat(((AgentEvent.Done) events.get(1)).stopReason()).isEqualTo("error");

        assertThat(m.finish(1, false)).isEmpty();
    }

    @Test
    void opencodeFinishIncludesStderrWhenExitingWithError() {
        OpenCodeStreamMapper m = new OpenCodeStreamMapper("opencode");
        List<AgentEvent> events = m.finish(1, false, "syntax error in command");
        assertThat(events).extracting(AgentEvent::type).containsExactly("error", "done");
        assertThat(((AgentEvent.Error) events.get(0)).message()).isEqualTo("opencode ended with exit code 1: syntax error in command");
    }

    @Test
    void mapperNamesResolveAndAnUnknownOneIsAReadableError() {
        assertThat(StreamMappers.create(null, "x")).as("the default when agent.json names none").isInstanceOf(ClaudeStreamMapper.class);
        assertThat(StreamMappers.create(StreamMappers.CLAUDE_STREAM_JSON, "x")).isInstanceOf(ClaudeStreamMapper.class);
        assertThat(StreamMappers.create(StreamMappers.OPENCODE_JSON, "x")).isInstanceOf(OpenCodeStreamMapper.class);
        assertThatThrownBy(() -> StreamMappers.create("no-such-mapper", "antigravity"))
                .isInstanceOf(no.syntakserror.lyngvi.core.api.SandboxException.class)
                .hasMessageContaining("no-such-mapper")
                .hasMessageContaining(StreamMappers.CLAUDE_STREAM_JSON);
    }

    @Test
    void exitingZeroWithoutPrintingAnythingIsItsOwnFailure() {
        // How a CLI that will not run without a terminal ends, and how Antigravity ends when it soft-denies an
        // action: nothing on stdout, exit 0, a note on stderr. Reported as 'ended without a result' it would
        // read like an answer that was simply empty.
        List<AgentEvent> events = new ClaudeStreamMapper("antigravity").finish(0, false, "tool 'run_command' was not approved");

        assertThat(events).extracting(AgentEvent::type).containsExactly("error", "done");
        assertThat(((AgentEvent.Error) events.get(0)).code()).isEqualTo("AGENT_EXIT");
        assertThat(((AgentEvent.Error) events.get(0)).message())
                .contains("antigravity")
                .contains("without printing a single event")
                .contains("was not approved");
    }

    @Test
    void aTurnThatReachedItsResultIsNotTreatedAsTheEmptyFailure() {
        ClaudeStreamMapper m = new ClaudeStreamMapper("antigravity");

        m.map("{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"s1\",\"model\":\"gemini-4\"}");
        List<AgentEvent> end = m.map("{\"type\":\"result\",\"subtype\":\"success\",\"usage\":{\"input_tokens\":3,\"output_tokens\":4}}");

        assertThat(((AgentEvent.Done) end.getLast()).stopReason()).isEqualTo("end_turn");
        assertThat(m.finish(0, false, null)).as("the result event already ended the turn").isEmpty();
    }

    /**
     * Antigravity's print mode, mapped from the output of a real turn rather than from a guess. Nothing in
     * it looks like Claude Code's: the envelope is {@code {"event": "<name>", "<name>": {…}}}, text arrives
     * as {@code text_delta} on a {@code step_update}, and tools are paired by {@code step_index} because
     * the format has no tool id. Reading it with {@code claude-stream-json} produced lines the mapper
     * parsed and understood nothing in, which is why a turn that had in fact answered was reported as
     * «ended with exit code 0 without a result».
     */
    @Test
    void antigravityStreamJsonMapsToTheEventContract() throws Exception {
        List<AgentEvent> events = map(new AntigravityStreamMapper("antigravity"), "antigravity/turn.jsonl");

        assertThat(events).extracting(AgentEvent::type).containsExactly(
                "start", "text", "tool_start", "tool_end", "text", "usage", "done");
        AgentEvent.Start start = (AgentEvent.Start) events.getFirst();
        assertThat(start.agent()).isEqualTo("antigravity");
        // The conversation id is on the envelope, not in the init payload.
        assertThat(start.agentSessionId()).isEqualTo("afab62e5-1412-496f-8e2f-9d9b6014852a");
        assertThat(((AgentEvent.Text) events.get(1)).delta()).isEqualTo("ok");
        AgentEvent.ToolStart tool = (AgentEvent.ToolStart) events.get(2);
        assertThat(tool.id()).isEqualTo("2");
        assertThat(tool.name()).isEqualTo("run_command");
        assertThat(tool.input()).contains("\"CommandLine\":\"ls -la\"");
        AgentEvent.ToolEnd end = (AgentEvent.ToolEnd) events.get(3);
        assertThat(end.id()).as("the two halves pair on step_index").isEqualTo("2");
        assertThat(end.output()).contains("Command exited with code 0");
        AgentEvent.Usage usage = (AgentEvent.Usage) events.get(5);
        assertThat(usage.input()).isEqualTo(9955);
        assertThat(usage.output()).isEqualTo(20);
        assertThat(usage.durationMs()).isEqualTo(1250L);
        assertThat(((AgentEvent.Done) events.getLast()).stopReason()).isEqualTo("end_turn");
    }

    /** {@code result.response} repeats the whole answer; emitting it after the deltas would say it twice. */
    @Test
    void antigravityDoesNotRepeatTheAnswerItAlreadyStreamed() {
        AntigravityStreamMapper m = new AntigravityStreamMapper("antigravity");
        m.map("{\"event\":\"step_update\",\"step_update\":{\"step_index\":1,\"state\":\"ACTIVE\",\"step_type\":\"agent_response\",\"text_delta\":\"ok\"}}");

        List<AgentEvent> end = m.map("{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":\"ok\",\"usage\":{}}}");

        assertThat(end).extracting(AgentEvent::type).containsExactly("usage", "done");
        // With no delta at all the answer would be lost, so then — and only then — the response stands in.
        AntigravityStreamMapper silent = new AntigravityStreamMapper("antigravity");
        assertThat(silent.map("{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":\"ok\",\"usage\":{}}}"))
                .extracting(AgentEvent::type).containsExactly("usage", "text", "done");
    }

    /** A failed turn carries its status in {@code result.status}, and the run must end on it rather than on the exit code. */
    @Test
    void antigravityReportsAFailedResultAsAnError() {
        AntigravityStreamMapper m = new AntigravityStreamMapper("antigravity");

        List<AgentEvent> end = m.map("{\"event\":\"result\",\"result\":{\"status\":\"RESOURCE_EXHAUSTED\",\"error\":\"quota\",\"usage\":{}}}");

        assertThat(end).extracting(AgentEvent::type).containsExactly("usage", "error", "done");
        assertThat(((AgentEvent.Error) end.get(1)).code()).isEqualTo("RESOURCE_EXHAUSTED");
        assertThat(((AgentEvent.Done) end.getLast()).stopReason()).isEqualTo("error");
        assertThat(m.finish(0, false, null)).as("the result event already ended the turn").isEmpty();
    }

    @Test
    void opencodeAccumulatesStepUsageAndDurationForLocalModels() {
        OpenCodeStreamMapper m = new OpenCodeStreamMapper("opencode");
        m.map("{\"type\":\"step_start\",\"timestamp\":1000,\"sessionID\":\"s1\",\"part\":{\"sessionID\":\"s1\",\"type\":\"step-start\"}}");
        List<AgentEvent> first = m.map("{\"type\":\"step_finish\",\"timestamp\":2000,\"sessionID\":\"s1\",\"part\":{\"sessionID\":\"s1\",\"type\":\"step-finish\",\"cost\":0,\"tokens\":{\"input\":100,\"output\":40,\"reasoning\":10,\"cache\":{\"read\":0,\"write\":0}}}}");
        m.map("{\"type\":\"step_start\",\"timestamp\":3000,\"sessionID\":\"s1\",\"part\":{\"sessionID\":\"s1\",\"type\":\"step-start\"}}");
        List<AgentEvent> second = m.map("{\"type\":\"step_finish\",\"timestamp\":4500,\"sessionID\":\"s1\",\"part\":{\"sessionID\":\"s1\",\"type\":\"step-finish\",\"cost\":0,\"tokens\":{\"input\":150,\"output\":75,\"reasoning\":0,\"cache\":{\"read\":20,\"write\":0}}}}");

        AgentEvent.Usage u1 = (AgentEvent.Usage) first.getFirst();
        assertThat(u1.output()).isEqualTo(50);
        assertThat(u1.durationMs()).isEqualTo(1000L);
        assertThat(u1.costUsd()).isNull();

        AgentEvent.Usage u2 = (AgentEvent.Usage) second.getFirst();
        assertThat(u2.input()).isEqualTo(250);
        assertThat(u2.output()).isEqualTo(125);
        assertThat(u2.cacheRead()).isEqualTo(20);
        assertThat(u2.durationMs()).isEqualTo(2500L);
        assertThat(u2.costUsd()).isNull();
    }

    @Test
    void opencodeEmitsUsageEvenWhenLocalModelOmitsTokens() {
        OpenCodeStreamMapper m = new OpenCodeStreamMapper("opencode");
        m.map("{\"type\":\"step_start\",\"timestamp\":1000,\"sessionID\":\"s1\",\"part\":{\"sessionID\":\"s1\",\"type\":\"step-start\"}}");
        m.map("{\"type\":\"text\",\"timestamp\":1500,\"sessionID\":\"s1\",\"part\":{\"sessionID\":\"s1\",\"type\":\"text\",\"text\":\"Hello\"}}");
        List<AgentEvent> finish = m.map("{\"type\":\"step_finish\",\"timestamp\":2000,\"sessionID\":\"s1\",\"part\":{\"sessionID\":\"s1\",\"type\":\"step-finish\"}}");

        assertThat(finish).hasSize(1);
        AgentEvent.Usage u = (AgentEvent.Usage) finish.getFirst();
        assertThat(u.input()).isEqualTo(0);
        assertThat(u.output()).isEqualTo(0);
        assertThat(u.durationMs()).isEqualTo(1000L);
        assertThat(u.costUsd()).isNull();
    }

    @Test
    void opencodeReportsTheLocalModelContextWindowOnUsage() {
        OpenCodeStreamMapper m = new OpenCodeStreamMapper("opencode");
        m.setContextMax(1_050_000L);
        m.map("{\"type\":\"step_start\",\"timestamp\":1000,\"sessionID\":\"s1\",\"part\":{\"sessionID\":\"s1\",\"type\":\"step-start\"}}");
        List<AgentEvent> finish = m.map("{\"type\":\"step_finish\",\"timestamp\":2000,\"sessionID\":\"s1\",\"part\":{\"sessionID\":\"s1\",\"type\":\"step-finish\",\"tokens\":{\"input\":1000,\"output\":200,\"reasoning\":0,\"cache\":{\"read\":100,\"write\":0}}}}");

        assertThat(finish).hasSize(1);
        AgentEvent.Usage u = (AgentEvent.Usage) finish.getFirst();
        assertThat(u.contextUsed()).isEqualTo(1300L);
        assertThat(u.contextMax()).isEqualTo(1_050_000L);
    }

    @Test
    void emptyThinkingAndTextBlocksProduceNoEvent() {
        ClaudeStreamMapper m = new ClaudeStreamMapper("claude-code");
        List<AgentEvent> events = m.map("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"abc\"},{\"type\":\"text\",\"text\":\"hi\"}]}}");
        assertThat(events).extracting(AgentEvent::type).containsExactly("text");
        assertThat(m.map("{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"\"},{\"type\":\"tool_use\",\"id\":\"t1\",\"name\":\"Bash\",\"input\":{}}]}}"))
                .extracting(AgentEvent::type).containsExactly("tool_start");
    }
}
