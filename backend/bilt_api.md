You can build a bidirectional LAVA-to-Bilt Travel architecture that connects Bilt’s live flight pricing with LAVA’s real-time customer data and venue network.
Because Bilt does not expose a public API for private user itineraries or Bilt Concierge, your hackathon implementation will combine Bilt’s unauthenticated flight endpoints with a LAVA event-driven webhook/schema layer.

1. Bilt Travel Flight Endpoint Structure

Bilt’s consumer travel portal runs on a white-label Duffel backend that exposes unauthenticated flight search endpoints. You can query this endpoint to populate real flight options, cash totals, and exact Bilt Points required (calculated at Bilt's 1.25 cents per point portal valuation).
• Endpoint: POST https://biltrewards.com (Note: Inspect the network tab on https://biltrewards.com during a live search to copy the exact current headers and Duffel-wrapped payload keys, as Bilt occasionally updates its edge gateway path).
• Request Payload Structure:json
{
"slices": [
{
"origin": "JFK",
"destination": "BOS",
"departure_date": "2027-04-15"
}
],
"passengers": [{ "type": "adult" }],
"cabin_class": "economy"
}
Use code with caution.
• Key Response Fields to Extract:
• offers[].id (Offer ID for deep-linking or checkout)
• offers[].total_amount & total_currency (Cash price)
• offers[].total_points_required (Exact Bilt Points cost)
• offers[].slices[].segments[] (Carrier, flight number, departure/arrival timestamps)

2. Bidirectional LAVA ↔ Bilt Data Schema

To handle both flows seamlessly in your demo, use a unified Trip Context State that listens for either a Bilt flight selection or a LAVA real-time activity event.
json
{
"user_context": {
"bilt_member_id": "usr_98234",
"loyalty_tier": "Gold",
"points_balance": 65000,
"lava_profile": {
"affinity_tags": ["live_sports", "craft_coffee", "indie_concerts"],
"recent_venue_checkins": ["Madison Square Garden", "Blue Bottle"],
"upcoming_tickets": [
{
"event_id": "evt_bos_01",
"venue": "TD Garden",
"city": "Boston",
"airport_code": "BOS",
"event_date": "2027-04-16T19:30:00Z"
}
]
}
},
"active_itinerary": {
"trigger_source": "BILT_FLIGHT_SELECTED",
"flight": {
"offer_id": "off_00009abcd",
"origin": "JFK",
"destination": "BOS",
"arrive_at": "2027-04-15T14:20:00Z",
"points_cost": 14800
},
"concierge_suggestions": [
{
"type": "ATTRACTION_OR_EVENT",
"source": "LAVA_VENUE_GRAPH",
"title": "Celtics vs. Knicks at TD Garden",
"matched_affinity": "live_sports",
"bilt_neighborhood_multiplier": "3X Points"
}
]
}
}
Use code with caution.

3. Implementing the Two Flows


Flow A: Flight Picked → LAVA Suggests Attractions & Events

1. User selects a flight from your Bilt flight search UI (origin: JFK, destination: BOS, dates: Apr 15–18).
2. Query LAVA User Profile: Fetch the user’s historical engagement tags, past venue check-ins, and purchase affinity from LAVA’s real-time engagement engine.
3. Filter Local Attractions & Bilt Neighborhood Partners: Match LAVA’s affinity tags against local attractions, venues, and Bilt Dining/Neighborhood merchants in the destination city during the flight window.
4. Inject into Itinerary: Append the suggested attractions into the Bilt itinerary view, highlighting bonus Bilt Points the user can earn on-site.

Flow B: LAVA Activity/Ticket Triggered → Bilt Auto-Builds Flight Plan

1. LAVA fires a real-time trigger: LAVA detects a user buying an event ticket in another city, hitting a loyalty milestone, or browsing a venue outside their home market (New York).
2. Auto-Calculate Travel Window: Subtract a buffer (e.g., 24 hours before event start) and add a return buffer to generate departure and return dates.
3. Auto-Fetch Bilt Flights: Fire an automated query to Bilt's flight search endpoint using the user's home airport (JFK/EWR) and the venue's nearest airport (BOS).
4. Surface "Bilt Concierge" Ready-to-Book Card: Present a pre-assembled Bilt Travel itinerary showing the exact flight, points cost, and a handoff to Bilt Checkout (POST /partner/cart/v1/sessions) so the user can book with Bilt Points in one click.

Hackathon Pitch Tips for the Bilt Track

• Highlight the Acquisition Synergy: Emphasize that Bilt acquired LAVA specifically to connect real-time fan/venue engagement with Bilt’s loyalty and travel ecosystem—your prototype directly demonstrates that closed loop.
• Show Real Points Math: Judges on the Bilt track look closely at accurate points mechanics. Display both the 1.25¢/point redemption value on flights and Neighborhood Dining/Event points earning on the LAVA-suggested attractions.
If you'd like, we can write the actual Node.js/Python handler to connect the flight search response to your attraction filter, or set up the Bilt Checkout cart payload for the final booking step. Which part are you building next?
