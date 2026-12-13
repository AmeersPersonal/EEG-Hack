CREATE TABLE IF NOT EXISTS venues(id TEXT PRIMARY KEY, body TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS games(id TEXT PRIMARY KEY, league TEXT, day TEXT,
    venue_id TEXT REFERENCES venues(id), body TEXT NOT NULL, observed INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS games_date ON games(day,league);
CREATE TABLE IF NOT EXISTS enrichment(venue_id TEXT REFERENCES venues(id), kind TEXT,
    body TEXT NOT NULL, observed INTEGER NOT NULL, PRIMARY KEY(venue_id,kind));
CREATE TABLE IF NOT EXISTS tickets(id TEXT PRIMARY KEY, game_id TEXT REFERENCES games(id),
    body TEXT NOT NULL, observed INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS runs(at INTEGER, source TEXT, count INTEGER, outcome TEXT);
;
-- SIMULATED / labeled LAVA prices (USD). simulated is always 1, price_source is scraped or simulated.
CREATE TABLE IF NOT EXISTS prices(id TEXT PRIMARY KEY, kind TEXT NOT NULL, ref_id TEXT NOT NULL, label TEXT,
    price_cents INTEGER NOT NULL, price_source TEXT NOT NULL CHECK(price_source IN ('scraped','simulated')),
    source_url TEXT, simulated INTEGER NOT NULL DEFAULT 1 CHECK(simulated=1), observed INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS prices_ref ON prices(ref_id,kind)
