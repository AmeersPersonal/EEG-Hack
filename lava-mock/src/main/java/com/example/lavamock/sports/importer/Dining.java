/* Public food listings. No SIMULATED / MOCK DATA is sent to providers. */
package com.example.lavamock.sports.importer;

import java.time.LocalDate;
import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

final class Dining {
    static final String NYC = "https://data.cityofnewyork.us/resource/43nn-pn8j.json";
    static final String PLACES = "https://api.geoapify.com/v2/places";

    static ObjectNode nearby(SportsHttp http, JsonNode venue, LocalDate today, String key) throws Exception {
        double lat = coordinate(venue,"lat"), lon = coordinate(venue,"lon");
        boolean geo = !key.isBlank();
        JsonNode rows;
        if (geo) {
            rows = http.json(PLACES, Map.of("categories","catering.restaurant,catering.cafe,catering.fast_food",
                    "filter","circle:"+lon+","+lat+",800", "bias","proximity:"+lon+","+lat,
                    "limit","50", "apiKey",key), "").required("features");
        } else {
            if (!Set.of("us-nyc-msg","mlb-3313","mlb-3289").contains(venue.required("id").asString()))
                throw new IllegalArgumentException("GEOAPIFY_API_KEY required outside NYC");
            rows = http.json(NYC, Map.of("$select","distinct camis,dba,building,street,cuisine_description,latitude,longitude",
                    "$where","latitude between "+(lat-.008)+" and "+(lat+.008)+" AND longitude between "
                            +(lon-.01)+" and "+(lon+.01)+" AND inspection_date > \""+today.minusDays(365)
                            +"T00:00:00\" AND dba IS NOT NULL", "$limit","5000"), "");
        }
        var found = new LinkedHashMap<String,ObjectNode>();
        for (var row : Schedules.array(rows)) {
            var p = geo ? row.required("properties") : row;
            String name = p.path(geo ? "name" : "dba").asString("");
            if (name.isBlank()) continue;
            double y = coordinate(p, geo ? "lat" : "latitude"), x = coordinate(p, geo ? "lon" : "longitude");
            double meters = Math.hypot(y-lat, (x-lon)*Math.cos(Math.toRadians(lat))) * 111195;
            if (meters > 800) continue;
            String address = geo ? p.path("formatted").asString("") :
                    (p.path("building").asString("")+" "+p.path("street").asString("")).strip();
            var item = SportsImport.JSON.createObjectNode().put("name",name).put("lat",y).put("lon",x)
                    .put("address",address).put("straightLineMeters",Math.round(meters));
            item.set("cuisine", geo ? p.path("catering").get("cuisine") : p.get("cuisine_description"));
            if (geo) item.set("hours",p.get("opening_hours"));
            found.put(name+"\n"+address,item);
        }
        var result = SportsImport.JSON.createObjectNode().put("source",geo ? PLACES : NYC);
        if (geo) result.put("attribution","Powered by Geoapify | © OpenStreetMap contributors");
        var items = result.putArray("items");
        found.values().stream().sorted(Comparator.comparingInt(p -> p.get("straightLineMeters").asInt()))
                .limit(30).forEach(items::add);
        return result;
    }

    private static double coordinate(JsonNode point, String key) {
        double n = Double.parseDouble(point.required(key).requireNonNull().asString());
        if (!Double.isFinite(n) || Math.abs(n) > (key.startsWith("lat") ? 90 : 180))
            throw new IllegalArgumentException("Invalid coordinates");
        return n;
    }
}
