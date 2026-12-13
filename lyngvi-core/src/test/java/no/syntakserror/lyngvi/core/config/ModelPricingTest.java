package no.syntakserror.lyngvi.core.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.nio.file.Path;
import java.util.Map;
import no.syntakserror.lyngvi.core.session.Conversation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelPricingTest {

    @TempDir Path tmp;

    @Test
    void savesLoadsAndResolvesExactAndProviderStrippedModels() throws Exception {
        Path file = tmp.resolve(".lyngvi-pricing.json");
        ModelPricing.Rate qwen = new ModelPricing.Rate(0.5, 1.5, 0.1, 0.2);
        ModelPricing.save(file, Map.of("qwen3-30b", qwen));

        ModelPricing loaded = ModelPricing.load(file);
        assertThat(loaded.forModel("qwen3-30b")).contains(qwen);
        assertThat(loaded.forModel("lmstudio/qwen3-30b")).contains(qwen);
        assertThat(loaded.forModel("LMSTUDIO/QWEN3-30B")).contains(qwen);
        assertThat(loaded.forModel("unknown-model")).isEmpty();
    }

    @Test
    void computesCostOnlyWhenApiReportedNone() {
        ModelPricing pricing = new ModelPricing(Map.of(
                "lmstudio/qwen3-30b", new ModelPricing.Rate(1.0, 2.0, 0.25, 0.5)));

        Conversation.Usage noApiCost = new Conversation.Usage(500_000, 250_000, 400_000, 100_000, null, null, null);
        // 0.5*1.0 + 0.25*2.0 + 0.4*0.25 + 0.1*0.5 = 0.5 + 0.5 + 0.1 + 0.05 = 1.15
        assertThat(pricing.resolveCost("lmstudio/qwen3-30b", noApiCost)).isCloseTo(1.15, within(1e-9));

        Conversation.Usage withApiCost = new Conversation.Usage(500_000, 250_000, 0, 0, 0.42, null, null);
        assertThat(pricing.resolveCost("lmstudio/qwen3-30b", withApiCost)).isCloseTo(0.42, within(1e-9));

        Conversation.Usage zeroApiCost = new Conversation.Usage(500_000, 250_000, 400_000, 100_000, 0.0, null, null);
        assertThat(pricing.resolveCost("lmstudio/qwen3-30b", zeroApiCost)).isCloseTo(1.15, within(1e-9));
    }

    @Test
    void parsesRatesWithDotOrCommaAndRejectsNegative() {
        assertThat(ModelPricing.parseRate("")).isEqualTo(0.0);
        assertThat(ModelPricing.parseRate("3.5")).isEqualTo(3.5);
        assertThat(ModelPricing.parseRate("0,25")).isEqualTo(0.25);
        assertThatThrownBy(() -> ModelPricing.parseRate("-1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ModelPricing.parseRate("abc")).isInstanceOf(IllegalArgumentException.class);
    }
}
