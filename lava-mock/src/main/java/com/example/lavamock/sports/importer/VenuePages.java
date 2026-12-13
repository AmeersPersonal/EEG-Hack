/* Public venue and ticket directories, separate from SIMULATED / MOCK DATA. */
package com.example.lavamock.sports.importer;

import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import tools.jackson.databind.JsonNode;

final class VenuePages {
    static final Map<String,String> DIRECTORIES = Map.of("NBA","https://nbatickets.nba.com/",
            "MLB","https://www.mlb.com/tickets");

    static Map<String,String> directory(String league, String html) {
        var document = Jsoup.parse(html, DIRECTORIES.get(league));
        var links = new HashMap<String,String>();
        if ("NBA".equals(league)) {
            for (var card : document.select(".team-links")) {
                var label = card.selectFirst(".team-name");
                if (label == null) continue;
                String name = label.text();
                String slug = name.equals("Trail Blazers") ? "blazers" : name.toLowerCase(Locale.ROOT);
                for (var a : card.select("a[href]")) {
                    if (!"More Options".equals(a.text())) continue;
                    URI uri = URI.create(a.absUrl("href"));
                    if (!Set.of("http","https").contains(uri.getScheme())) continue;
                    String path = uri.getRawPath().replaceFirst("/$","");
                    boolean valid = switch (name) {
                        case "Mavericks" -> "www.mavs.com".equals(uri.getAuthority()) && path.equals("/tickets");
                        case "Rockets" -> "www.toyotacenter.com".equals(uri.getAuthority())
                                && path.equals("/teams/detail/houston-rockets");
                        default -> "www.nba.com".equals(uri.getAuthority()) && slug.matches("[a-z0-9]+")
                                && Set.of("/"+slug+"/tickets", "/"+slug+"/tickets/index.html",
                                        "/"+slug+"/ticketcentral").contains(path);
                    };
                    if (valid) add(links, name.equals("Sixers") ? "76ers" : name, uri);
                }
            }
        } else {
            for (var a : document.select("a[href*=/tickets]")) {
                String name = a.text();
                if (name.isBlank()) continue;
                URI uri = URI.create(a.absUrl("href"));
                if (!"https".equals(uri.getScheme()) || !"www.mlb.com".equals(uri.getAuthority())
                        || !uri.getRawPath().matches("/[a-z]+/tickets/?")) continue;
                String slug = uri.getPath().split("/")[1];
                boolean valid = switch (slug) {
                    case "dbacks" -> name.equals("Arizona Diamondbacks");
                    case "athletics" -> name.equals("Athletics");
                    default -> name.contains(" ") && name.replace(" ","").toLowerCase(Locale.ROOT).endsWith(slug);
                };
                if (valid) add(links, name, uri);
            }
        }
        if (links.size() != 30 || new HashSet<>(links.values()).size() != 30)
            throw new IllegalArgumentException("Incomplete directory");
        return links;
    }

    private static final Pattern FROM = Pattern.compile("(?i)\\bfrom\\s*\\$\\s?(\\d{1,4})(?:\\.(\\d{2}))?");

    /**
     * Best effort: a visible "from $X" next to each team on the directory page, in cents. Teams
     * with no such text are left out (their games keep a SIMULATED price).
     */
    static Map<String,Long> fromPrices(String league, String html) {
        var document = Jsoup.parse(html, DIRECTORIES.get(league));
        var prices = new HashMap<String,Long>();
        if ("NBA".equals(league)) {
            for (var card : document.select(".team-links")) {
                var label = card.selectFirst(".team-name");
                if (label == null) continue;
                String name = label.text().equals("Sixers") ? "76ers" : label.text();
                from(card.text()).ifPresent(c -> prices.putIfAbsent(name, c));
            }
        } else {
            for (var a : document.select("a[href*=/tickets]")) {
                if (a.text().isBlank() || a.parent() == null) continue;
                from(a.parent().text()).ifPresent(c -> prices.putIfAbsent(a.text(), c));
            }
        }
        return prices;
    }

    /** The first "from $X" in a text, in cents ($1 to $2,000), or empty. */
    static Optional<Long> from(String text) {
        var m = FROM.matcher(text);
        if (!m.find()) return Optional.empty();
        long cents = Long.parseLong(m.group(1)) * 100 + (m.group(2) == null ? 0 : Long.parseLong(m.group(2)));
        return cents >= 100 && cents <= 200_000 ? Optional.of(cents) : Optional.empty();
    }

    private static void add(Map<String,String> links, String name, URI uri) {
        String link = "https://" + uri.getAuthority() + uri.getRawPath();
        if (!link.equals(links.getOrDefault(name, link))) throw new IllegalArgumentException("Ambiguous link");
        links.put(name, link);
    }

    static Optional<String> link(JsonNode game, Map<String,String> links) {
        if (!game.path("status").asString("").equals("scheduled") || game.path("neutralSite").asBoolean(false))
            return Optional.empty();
        String home = game.required("home").asString();
        if ("MLB".equals(game.required("league").asString())) return Optional.ofNullable(links.get(home));
        var matches = links.keySet().stream().filter(k -> home.endsWith(" " + k)).toList();
        return matches.size() == 1 ? Optional.of(links.get(matches.getFirst())) : Optional.empty();
    }

    static List<Map<String,Object>> guide(String id, String html) {
        var doc = Jsoup.parse(html);
        List<Map<String,Object>> facts = new ArrayList<>();
        switch (id) {
            case "us-mia-kaseya" -> {
                var section = Pattern.compile("(.+?)\\s*-\\s*Sections?\\s+([\\d, ]+)", Pattern.CASE_INSENSITIVE);
                for (Element e : doc.select(".faq_question p")) {
                    var m = section.matcher(e.text());
                    if (m.matches()) facts.add(Map.of("kind","concession","name",m.group(1),
                            "sections",m.group(2).split("[, ]+")));
                }
            }
            case "us-dal-aac" -> {
                for (Element title : doc.select("dt.faq_list_item")) {
                    Element next = title.nextElementSibling();
                    if (next == null || !next.is("dd")) continue;
                    String location = next.text().split("(?i)Menu\\s*:", 2)[0].strip();
                    if (location.matches("(?i)Locations?\\s*:.*")) facts.add(Map.of("kind","concession",
                            "name",title.text(),"location",location.substring(0, Math.min(250,location.length()))));
                }
            }
            case "us-nyc-msg" -> {
                if (doc.text().contains("FreeMSGWIFI")) facts.add(Map.of("kind","amenity","name","Free Wi-Fi"));
            }
            case "us-la-crypto" -> {
                for (Element p : doc.select("p")) {
                    if (!p.text().startsWith("Guest Services Centers are located")) continue;
                    var aisles = Pattern.compile("aisle ([A-Z]\\d+)").matcher(p.text()).results()
                            .map(m -> m.group(1)).toList();
                    if (!aisles.isEmpty()) facts.add(Map.of("kind","guest_services","oppositeAisles",aisles));
                }
            }
        }
        if (facts.isEmpty()) throw new IllegalArgumentException("No guide facts");
        return facts;
    }
}
