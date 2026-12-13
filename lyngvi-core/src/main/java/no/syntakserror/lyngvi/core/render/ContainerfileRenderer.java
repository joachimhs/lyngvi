package no.syntakserror.lyngvi.core.render;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import no.syntakserror.lyngvi.core.api.ErrorCode;
import no.syntakserror.lyngvi.core.api.SandboxException;
import no.syntakserror.lyngvi.core.ask.AgentDescriptor;

/** {@code Containerfile} = base + toolchain fragments in profile order (spec §7.1–7.2). */
public final class ContainerfileRenderer {

    private static final List<String> NEEDS_JAVA = List.of("kotlin", "maven", "gradle");

    private ContainerfileRenderer() {}

    static String render(RenderInputs in) {
        return render(in, in.profile().toolchains(), null);
    }

    /** The agent's image: base + the profile's toolchains + the agent's required fragments + the agent fragment. */
    static String renderAgent(RenderInputs in, AgentDescriptor agent) {
        List<String> toolchains = new ArrayList<>(in.profile().toolchains());
        for (String r : agent.requires()) {
            if (!toolchains.contains(r)) toolchains.add(r);
        }
        return render(in, toolchains, agent);
    }

    /** Image label naming the toolchain fragments the image was built with. */
    public static final String TOOLCHAINS_LABEL = "no.syntakserror.lyngvi.toolchains";
    /** Image label recording a short SHA-256 over the selected toolchain fragments' contents (emitted when custom fragments are used). */
    public static final String TOOLCHAINS_HASH_LABEL = "no.syntakserror.lyngvi.toolchains.sha256";

    private static String render(RenderInputs in, List<String> toolchains, AgentDescriptor agent) {
        boolean hasJava = toolchains.stream().anyMatch(t -> t.startsWith("java"));
        for (String t : toolchains) {
            if (NEEDS_JAVA.contains(t) && !hasJava) {
                throw new SandboxException(ErrorCode.VALIDATION_FAILED,
                        "Toolchain '" + t + "' requires a java toolchain (java17, java21 or java25) in profile.toolchains",
                        Map.of("toolchain", t));
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(substitute(InPlace.read(in.paths().imageBase()), in));
        boolean hasCustom = false;
        for (String t : toolchains) {
            Path fragment = in.paths().imageFragment(t);
            if (!Files.isRegularFile(fragment)) {
                throw new SandboxException(ErrorCode.VALIDATION_FAILED,
                        "Unknown toolchain '" + t + "' in profile.toolchains (no " + fragment + ")", Map.of("toolchain", t));
            }
            String text = InPlace.read(fragment);
            if (!isBundled(t)) {
                hasCustom = true;
                sb.append('\n').append(ensureAgentUser(text));
            } else {
                sb.append('\n').append(text);
            }
        }
        // Recorded in the image so the host can tell whether the built image matches the profile.
        sb.append("\nLABEL " + TOOLCHAINS_LABEL + "=\"").append(String.join(",", toolchains)).append("\"\n");
        if (hasCustom) {
            sb.append("LABEL " + TOOLCHAINS_HASH_LABEL + "=\"").append(toolchainsDigest(in.paths(), toolchains)).append("\"\n");
        }
        if (agent != null) {
            sb.append('\n').append(InPlace.read(agent.dir().resolve("image.Containerfile")));
        }
        return sb.toString();
    }

    /** True when any toolchain in {@code toolchains} is user-defined (not in the Lyngvi bundle). */
    public static boolean hasCustomToolchain(List<String> toolchains) {
        for (String t : toolchains) {
            if (!isBundled(t)) return true;
        }
        return false;
    }

    /** Short deterministic SHA-256 hex digest over the selected toolchain fragments' contents. */
    public static String toolchainsDigest(no.syntakserror.lyngvi.core.config.Paths paths, List<String> toolchains) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            for (String t : toolchains) {
                md.update(t.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                md.update((byte) 0);
                Path fragment = paths.imageFragment(t);
                if (Files.isRegularFile(fragment)) {
                    md.update(Files.readAllBytes(fragment));
                }
                md.update((byte) 0);
            }
            return java.util.HexFormat.of().formatHex(md.digest()).substring(0, 16);
        } catch (java.security.NoSuchAlgorithmException | java.io.IOException e) {
            throw new SandboxException(ErrorCode.INTERNAL, "Cannot hash toolchain fragments: " + e.getMessage(), e);
        }
    }

    private static boolean isBundled(String name) {
        return no.syntakserror.lyngvi.core.template.Templates.index()
                .contains("image/fragments/" + name + ".Containerfile");
    }

    /** Guarantees a custom fragment returns the build stage to {@code USER agent}. */
    private static String ensureAgentUser(String fragment) {
        String lastDirective = "";
        for (String raw : fragment.split("\\R")) {
            String s = raw.strip();
            if (!s.isEmpty() && !s.startsWith("#")) lastDirective = s;
        }
        if (lastDirective.equals("USER agent")) return fragment;
        return fragment + (fragment.endsWith("\n") ? "" : "\n") + "USER agent\n";
    }

    static String substitute(String template, RenderInputs in) {
        return template
                .replace("{{UID}}", String.valueOf(in.config().uid()))
                .replace("{{GID}}", String.valueOf(in.config().gid()))
                .replace("{{GIT_NAME}}", in.profile().git().committer().name())
                .replace("{{GIT_EMAIL}}", in.profile().git().committer().email())
                .replace("{{VERSION}}", in.version())
                .replace("{{PREFIX}}", in.prefix())
                .replace("{{PROJECT}}", in.project());
    }

    static List<String> fragmentsOf(RenderInputs in) {
        return new ArrayList<>(in.profile().toolchains());
    }

    /** Every toolchain some session image carries: the profile's, then what the enabled agents require. */
    static List<String> imageToolchains(RenderInputs in) {
        List<String> toolchains = new ArrayList<>(in.profile().toolchains());
        for (AgentDescriptor a : in.agents()) {
            for (String r : a.requires()) {
                if (!toolchains.contains(r)) toolchains.add(r);
            }
        }
        return toolchains;
    }
}
