CREATE TABLE IF NOT EXISTS venues(id TEXT PRIMARY KEY, body TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS games(id TEXT PRIMARY KEY, league TEXT, day TEXT,
    venue_id TEXT REFERENCES venues(id), body TEXT NOT NULL, observed INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS games_date ON games(day,league);
CREATE TABLE IF NOT EXISTS enrichment(venue_id TEXT REFERENCES venues(id), kind TEXT,
    body TEXT NOT NULL, observed INTEGER NOT NULL, PRIMARY KEY(venue_id,kind));
CREATE TABLE IF NOT EXISTS tickets(id TEXT PRIMARY KEY, game_id TEXT REFERENCES games(id),
    body TEXT NOT NULL, observed INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS runs(at INTEGER, source TEXT, count INTEGER, outcome TEXT);
