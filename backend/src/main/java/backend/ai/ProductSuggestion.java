package backend.ai;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.json.JsonMapper;

import backend.checkout.Rewards;

/**
 * ============================================================================
 * @file: ProductSuggestion
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   POST /suggestions. Ranks products by the member's preferences plus what similar shoppers
 *   bought (Jaccard similarity). Catalogue and shoppers are SAMPLE DATA from
 *   product-sample.json. No model or external calls; nothing about the member is stored.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   "You might like this": picks based on your tastes and on people like you (demo data).
 * ============================================================================
 */
@RestController
public class ProductSuggestion {

    private static final int LIMIT = 3;

    /**
     * ============================================================================
     * @function: Product
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Catalogue entry with preference tags. priceCents is a SIMULATED LAVA price
     *   (priceSource "simulated", simulated true); BILT sample items have priceCents null, since
     *   only Bilt tools may price a Bilt item.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Something that can be suggested, with a clearly labeled demo price when it is a LAVA item.
     * ============================================================================
     */
    record Product(String id, String name, Rewards.Partner partner, List<String> tags, Long priceCents,
                   String priceSource, Boolean simulated) {
    }

    /**
     * ============================================================================
     * @function: Shopper
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Preferences and purchased product ids. Used for sample shoppers and as the request body.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What someone likes and has bought.
     * ============================================================================
     */
    record Shopper(List<String> preferences, List<String> bought) {
    }

    /**
     * ============================================================================
     * @function: Catalog
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Shape of product-sample.json.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The demo products and shoppers.
     * ============================================================================
     */
    record Catalog(List<Product> products, List<Shopper> shoppers) {
    }

    /**
     * ============================================================================
     * @function: Suggestion
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A ranked product, why it was picked, and sample=true for demo data.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One recommendation and the reason for it.
     * ============================================================================
     */
    record Suggestion(String id, String name, Rewards.Partner partner, String reason, boolean sample,
                      Long priceCents, String priceSource) {
    }

    private final Catalog catalog;

    /**
     * ============================================================================
     * @function: ProductSuggestion
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Reads the sample file once; fails startup if it is unreadable.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Loads the demo data.
     * ============================================================================
     */
    ProductSuggestion() {
        try (InputStream in = new ClassPathResource("product-sample.json").getInputStream()) {
            catalog = JsonMapper.builder().build().readValue(in, Catalog.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * ============================================================================
     * @function: suggest
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Score = share of the product's tags the member prefers (0-1) + similarity-weighted share
     *   of similar shoppers who bought it (0-1). Skips bought items. With no match at all, ranks
     *   by popularity. Returns up to 3; 400 for more than 100 preferences or purchases.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Finds your top three new things to try.
     * ============================================================================
     */
    @PostMapping(path = "/suggestions", consumes = MediaType.APPLICATION_JSON_VALUE)
    List<Suggestion> suggest(@RequestBody Shopper member) {
        Set<String> likes = clean(member.preferences());
        Set<String> bought = clean(member.bought());
        List<Double> similarity = catalog.shoppers().stream()
                .map(other -> similarity(likes, bought, other)).toList();
        double total = similarity.stream().mapToDouble(Double::doubleValue).sum();

        record Scored(Product product, double taste, double peers, long popularity) {
        }
        List<Scored> scored = catalog.products().stream()
                .filter(p -> !bought.contains(p.id()))
                .map(p -> {
                    double taste = (double) p.tags().stream().filter(likes::contains).count() / p.tags().size();
                    double peers = 0;
                    long popularity = 0;
                    for (int i = 0; i < catalog.shoppers().size(); i++) {
                        if (catalog.shoppers().get(i).bought().contains(p.id())) {
                            popularity++;
                            peers += total == 0 ? 0 : similarity.get(i) / total;
                        }
                    }
                    return new Scored(p, taste, peers, popularity);
                })
                .toList();
        boolean matched = scored.stream().anyMatch(s -> s.taste() + s.peers() > 0);

        return scored.stream()
                .filter(s -> !matched || s.taste() + s.peers() > 0)
                .sorted(Comparator.<Scored>comparingDouble(s -> s.taste() + s.peers())
                        .thenComparingLong(Scored::popularity).reversed())
                .limit(LIMIT)
                .map(s -> new Suggestion(s.product().id(), s.product().name(), s.product().partner(),
                        !matched ? "Popular with other shoppers"
                                : s.taste() > 0 && s.peers() > 0 ? "Matches your interests and similar shoppers bought it"
                                : s.taste() > 0 ? "Matches your interests" : "Similar shoppers bought it",
                        true, s.product().priceCents(), s.product().priceSource()))
                .toList();
    }

    /**
     * ============================================================================
     * @function: similarity
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Jaccard overlap of preferences and purchases together, from 0 to 1.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   How much another shopper is like you.
     * ============================================================================
     */
    private static double similarity(Set<String> likes, Set<String> bought, Shopper other) {
        long shared = other.preferences().stream().filter(likes::contains).count()
                + other.bought().stream().filter(bought::contains).count();
        long union = likes.size() + bought.size() + other.preferences().size() + other.bought().size() - shared;
        return union == 0 ? 0 : (double) shared / union;
    }

    /**
     * ============================================================================
     * @function: clean
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Trims and lower-cases input into a set, dropping blanks. Null is empty; over 100 is 400.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Tidies what you typed.
     * ============================================================================
     */
    private static Set<String> clean(List<String> values) {
        Set<String> result = new HashSet<>();
        if (values == null) {
            return result;
        }
        if (values.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Send at most 100 values.");
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                result.add(value.trim().toLowerCase(Locale.ROOT));
            }
        }
        return result;
    }
}
