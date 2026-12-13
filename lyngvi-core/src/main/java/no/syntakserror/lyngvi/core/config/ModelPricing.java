package no.syntakserror.lyngvi.core.config;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import no.syntakserror.lyngvi.core.session.Conversation;

/**
 * User-supplied per-model token prices (USD per 1 million tokens), used whenever an agent or API does not
 * report a turn's dollar cost itself (for example local LM Studio / Ollama models or agents without billing output).
 * Stored in {@code ~/.lyngvi-pricing.json} so the same rates apply across every sandbox on this machine.
 */
public final class ModelPricing {

    public static final String FILE_NAME = ".lyngvi-pricing.json";
    public static final ModelPricing EMPTY = new ModelPricing(Map.of());

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    /** Price per 1 million tokens in USD. */
    public record Rate(double inputPerMillion, double outputPerMillion, double cacheReadPerMillion, double cacheWritePerMillion) {

        public Rate {
            if (!Double.isFinite(inputPerMillion) || inputPerMillion < 0) {
                throw new IllegalArgumentException("inputPerMillion must be >= 0");
            }
            if (!Double.isFinite(outputPerMillion) || outputPerMillion < 0) {
                throw new IllegalArgumentException("outputPerMillion must be >= 0");
            }
            if (!Double.isFinite(cacheReadPerMillion) || cacheReadPerMillion < 0) {
                throw new IllegalArgumentException("cacheReadPerMillion must be >= 0");
            }
            if (!Double.isFinite(cacheWritePerMillion) || cacheWritePerMillion < 0) {
                throw new IllegalArgumentException("cacheWritePerMillion must be >= 0");
            }
        }

        public double costUsd(long input, long output, long cacheRead, long cacheWrite) {
            return (input * inputPerMillion
                    + output * outputPerMillion
                    + cacheRead * cacheReadPerMillion
                    + cacheWrite * cacheWritePerMillion) / 1_000_000.0;
        }

        public double costUsd(Conversation.Usage u) {
            return costUsd(u.input(), u.output(), u.cacheRead(), u.cacheWrite());
        }
    }

    private final Map<String, Rate> rates;
    private final Map<String, Rate> byLower;

    public ModelPricing(Map<String, Rate> rates) {
        Map<String, Rate> copy = new LinkedHashMap<>();
        Map<String, Rate> lower = new LinkedHashMap<>();
        if (rates != null) {
            for (Map.Entry<String, Rate> e : rates.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) continue;
                String id = e.getKey().strip();
                if (id.isEmpty()) continue;
                copy.put(id, e.getValue());
                lower.put(id.toLowerCase(Locale.ROOT), e.getValue());
            }
        }
        this.rates = Collections.unmodifiableMap(copy);
        this.byLower = Collections.unmodifiableMap(lower);
    }

    public static Path fileInHome(Path home) {
        return home.resolve(FILE_NAME);
    }

    public static ModelPricing inHome(Path home) {
        return load(fileInHome(home));
    }

    public static ModelPricing load(Path file) {
        if (file == null || !Files.isRegularFile(file)) return EMPTY;
        try {
            Map<String, Rate> loaded = JSON.readValue(file.toFile(), new TypeReference<>() {});
            return new ModelPricing(loaded);
        } catch (IOException | RuntimeException ignored) {
            return EMPTY;
        }
    }

    public static void save(Path file, Map<String, Rate> rates) throws IOException {
        ModelPricing clean = new ModelPricing(rates);
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), ".lyngvi-pricing", ".tmp");
        Files.writeString(tmp, JSON.writeValueAsString(clean.rates()) + "\n", StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public Map<String, Rate> rates() {
        return rates;
    }

    public boolean isEmpty() {
        return rates.isEmpty();
    }

    /**
     * Looks up a manual rate for {@code model}: exact case-insensitive match first, then without a leading
     * {@code provider/} prefix (so an entry for {@code qwen3-30b} also matches {@code lmstudio/qwen3-30b}).
     */
    public Optional<Rate> forModel(String model) {
        if (model == null || model.isBlank() || byLower.isEmpty()) return Optional.empty();
        String key = model.strip().toLowerCase(Locale.ROOT);
        Rate direct = byLower.get(key);
        if (direct != null) return Optional.of(direct);
        int slash = key.indexOf('/');
        if (slash > 0 && slash < key.length() - 1) {
            Rate stripped = byLower.get(key.substring(slash + 1));
            if (stripped != null) return Optional.of(stripped);
        }
        return Optional.empty();
    }

    /**
     * Returns the API-reported cost when positive, otherwise computes it from the manual rate for {@code model}
     * (so older conversations that stored {@code 0.0} for local/unpriced models still pick up manual rates).
     */
    public Double resolveCost(String model, Conversation.Usage u) {
        if (u == null) return null;
        if (u.costUsd() != null && u.costUsd() > 0.0) return u.costUsd();
        Double manual = forModel(model).map(r -> r.costUsd(u)).orElse(null);
        return manual != null ? manual : u.costUsd();
    }

    /** Parses a non-negative USD/1M rate from user input; blank text means {@code 0.0}. */
    public static double parseRate(String text) {
        if (text == null || text.isBlank()) return 0.0;
        String normalized = text.strip().replace(',', '.');
        double v = Double.parseDouble(normalized);
        if (!Double.isFinite(v) || v < 0) throw new IllegalArgumentException("Rate must be >= 0: " + text);
        return v;
    }
}
