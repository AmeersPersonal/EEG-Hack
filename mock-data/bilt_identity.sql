-- =====================================================================
-- SIMULATED / MOCK DATA: fictional people, example.com emails, no real
-- credentials. Hackathon prototype only. Not affiliated with, and not
-- real data from, Bilt or LAVA.
--
-- SQLite schema + seed for the Bilt <-> LAVA identity layer.
-- Re-runnable: drops all tables first.
--   sqlite3 mock-data/bilt_identity.db < mock-data/bilt_identity.sql
--
-- NOTE: the Java loader strips "--" comments and then splits statements
-- on semicolons, so never put a semicolon inside a string literal.
-- =====================================================================

PRAGMA foreign_keys = ON;

DROP TABLE IF EXISTS exchange_transactions;
DROP TABLE IF EXISTS exchange_rates;
DROP TABLE IF EXISTS loyalty_tiers;
DROP TABLE IF EXISTS team_currencies;
DROP TABLE IF EXISTS identity_links;
DROP TABLE IF EXISTS dining_partners;
DROP TABLE IF EXISTS lava_fans;
DROP TABLE IF EXISTS bilt_members;

CREATE TABLE bilt_members (
    bilt_member_id  TEXT    PRIMARY KEY,
    name            TEXT    NOT NULL,
    email           TEXT    NOT NULL UNIQUE,
    city            TEXT    NOT NULL,
    state           TEXT    NOT NULL CHECK (length(state) = 2 AND state = upper(state)),
    zip             TEXT    NOT NULL CHECK (length(zip) = 5),
    bilt_status     TEXT    NOT NULL CHECK (bilt_status IN ('Blue', 'Silver', 'Gold', 'Platinum')),
    points_balance  INTEGER NOT NULL CHECK (points_balance >= 0)
);

CREATE TABLE lava_fans (
    lava_fan_id  TEXT PRIMARY KEY,
    team         TEXT NOT NULL,
    league       TEXT NOT NULL,
    pass_id      TEXT NOT NULL UNIQUE
);

-- One Bilt member <-> one LAVA fan, only after explicit consent.
CREATE TABLE identity_links (
    bilt_member_id  TEXT NOT NULL UNIQUE REFERENCES bilt_members (bilt_member_id),
    lava_fan_id     TEXT NOT NULL UNIQUE REFERENCES lava_fans (lava_fan_id),
    consent_scope   TEXT NOT NULL CHECK (consent_scope IN ('profile_only', 'profile_and_checkins', 'full')),
    consented_at    TEXT NOT NULL,  -- ISO 8601 UTC, e.g. 2026-11-14T18:22:05Z
    PRIMARY KEY (bilt_member_id, lava_fan_id)
);

-- One mock Bilt dining partner per city, near the home venue.
CREATE TABLE dining_partners (
    partner_id               TEXT    PRIMARY KEY,
    name                     TEXT    NOT NULL,
    city                     TEXT    NOT NULL,
    state                    TEXT    NOT NULL CHECK (length(state) = 2),
    venue                    TEXT    NOT NULL,
    cuisine                  TEXT    NOT NULL,
    points_multiplier        REAL    NOT NULL CHECK (points_multiplier >= 1.0),
    walk_minutes_from_venue  INTEGER NOT NULL CHECK (walk_minutes_from_venue >= 0)
);

-- ---------------------------------------------------------------------
-- Seed (all fictional)
-- ---------------------------------------------------------------------
INSERT INTO bilt_members (bilt_member_id, name, email, city, state, zip, bilt_status, points_balance) VALUES
    ('BLT-1001', 'Maya Rivera',  'maya.rivera@example.com',  'Miami',       'FL', '33132', 'Gold',      48250),
    ('BLT-1002', 'Derek Okafor', 'derek.okafor@example.com', 'Dallas',      'TX', '75219', 'Silver',    12400),
    ('BLT-1003', 'Priya Shah',   'priya.shah@example.com',   'New York',    'NY', '10001', 'Platinum', 131900),
    ('BLT-1004', 'Jordan Kim',   'jordan.kim@example.com',   'Los Angeles', 'CA', '90015', 'Blue',       2150);

INSERT INTO lava_fans (lava_fan_id, team, league, pass_id) VALUES
    ('LVA-2001', 'Miami Heat',         'NBA', 'PASS-MIA-0001'),
    ('LVA-2002', 'Dallas Mavericks',   'NBA', 'PASS-DAL-0002'),
    ('LVA-2003', 'New York Knicks',    'NBA', 'PASS-NYK-0003'),
    ('LVA-2004', 'Los Angeles Lakers', 'NBA', 'PASS-LAL-0004');

-- BLT-1004 / LVA-2004 (Los Angeles) intentionally NOT linked: consent-flow demo.
INSERT INTO identity_links (bilt_member_id, lava_fan_id, consent_scope, consented_at) VALUES
    ('BLT-1001', 'LVA-2001', 'full',                 '2026-11-14T18:22:05Z'),
    ('BLT-1002', 'LVA-2002', 'profile_and_checkins', '2026-11-20T01:47:31Z'),
    ('BLT-1003', 'LVA-2003', 'full',                 '2026-12-02T15:09:12Z');

INSERT INTO dining_partners (partner_id, name, city, state, venue, cuisine, points_multiplier, walk_minutes_from_venue) VALUES
    ('DP-MIA-01', 'Biscayne Ember Grill (mock)',    'Miami',       'FL', 'Kaseya Center',            'Cuban-American grill', 3.0, 4),
    ('DP-DAL-01', 'Victory Park Smokehouse (mock)', 'Dallas',      'TX', 'American Airlines Center', 'Texas barbecue',       2.0, 6),
    ('DP-NYC-01', 'Penn Plaza Noodle Bar (mock)',   'New York',    'NY', 'Madison Square Garden',    'Noodles and dumplings', 2.5, 3),
    ('DP-LAX-01', 'Figueroa Taco Collective (mock)','Los Angeles', 'CA', 'Crypto.com Arena',         'Tacos',                2.0, 9);

-- =====================================================================
-- Team loyalty points (SIMULATED)
--
-- LAVA is white-label: every team runs its own branded points currency,
-- ledger, tiers and rewards. Bilt runs one network-wide currency (Bilt
-- Points). These tables model converting team points into Bilt Points.
--
-- MADE UP: every currency name, earn rule, tier, exchange rate, minimum,
-- cap and bonus below was invented for this demo. None of it is a real
-- team, LAVA or Bilt program or rate.
--
-- All point amounts are whole numbers (INTEGER). No floating point.
-- =====================================================================

-- One mock currency per team. team matches lava_fans.team exactly.
-- streak_bonus is paid on each home check-in once a fan has 3+ home games
-- in a row (made-up rule).
CREATE TABLE team_currencies (
    team               TEXT    PRIMARY KEY,
    currency_name      TEXT    NOT NULL UNIQUE,
    points_per_dollar  INTEGER NOT NULL CHECK (points_per_dollar > 0),
    checkin_bonus      INTEGER NOT NULL CHECK (checkin_bonus >= 0),
    streak_bonus       INTEGER NOT NULL CHECK (streak_bonus >= 0)
);

-- Each team's own fan tiers, reached by lifetime points earned (made up).
CREATE TABLE loyalty_tiers (
    team                 TEXT    NOT NULL REFERENCES team_currencies (team),
    tier_name            TEXT    NOT NULL,
    min_lifetime_points  INTEGER NOT NULL CHECK (min_lifetime_points >= 0),
    PRIMARY KEY (team, tier_name),
    UNIQUE (team, min_lifetime_points)
);

-- MADE-UP EXCHANGE RATES. Not real LAVA, Bilt or team rates.
--   bilt_points = floor(team_points / team_points_per_bilt_point)
--   on the 1st of the month (UTC), add floor(bilt_points * rent_day_bonus_pct / 100)
-- min_exchange and daily_exchange_cap are in team points, per fan, per UTC day.
CREATE TABLE exchange_rates (
    team                        TEXT    PRIMARY KEY REFERENCES team_currencies (team),
    team_points_per_bilt_point  INTEGER NOT NULL CHECK (team_points_per_bilt_point > 0),
    min_exchange                INTEGER NOT NULL CHECK (min_exchange >= team_points_per_bilt_point),
    daily_exchange_cap          INTEGER NOT NULL CHECK (daily_exchange_cap >= min_exchange),
    rent_day_bonus_pct          INTEGER NOT NULL CHECK (rent_day_bonus_pct BETWEEN 0 AND 100)
);

-- Completed team-points -> Bilt Points exchanges. The matching JSON ledger
-- entry carries the same id as exchange_id.
CREATE TABLE exchange_transactions (
    id                    INTEGER PRIMARY KEY AUTOINCREMENT,
    bilt_member_id        TEXT    NOT NULL REFERENCES bilt_members (bilt_member_id),
    lava_fan_id           TEXT    NOT NULL REFERENCES lava_fans (lava_fan_id),
    team_points_spent     INTEGER NOT NULL CHECK (team_points_spent > 0),
    bilt_points_received  INTEGER NOT NULL CHECK (bilt_points_received > 0),
    created_at            TEXT    NOT NULL  -- ISO 8601 UTC
);

INSERT INTO team_currencies (team, currency_name, points_per_dollar, checkin_bonus, streak_bonus) VALUES
    ('Miami Heat',         'HeatPoints',    10, 250,  500),
    ('Dallas Mavericks',   'MavsPoints',    12, 100,  300),
    ('New York Knicks',    'KnicksPoints',   5, 300, 1000),
    ('Los Angeles Lakers', 'LakersPoints',  15, 200,  400);

INSERT INTO loyalty_tiers (team, tier_name, min_lifetime_points) VALUES
    ('Miami Heat',         'Ember',              0),
    ('Miami Heat',         'Blaze',          10000),
    ('Miami Heat',         'Inferno',        40000),
    ('Dallas Mavericks',   'Rider',              0),
    ('Dallas Mavericks',   'Ranger',          5000),
    ('Dallas Mavericks',   'Lone Star',      15000),
    ('New York Knicks',    'Garden Rookie',      0),
    ('New York Knicks',    'Garden Regular',  6000),
    ('New York Knicks',    'Garden Icon',    25000),
    ('Los Angeles Lakers', 'Sixth Man',          0),
    ('Los Angeles Lakers', 'Starting Five',   3000),
    ('Los Angeles Lakers', 'Banner Club',    12000);

-- MADE-UP rates (see note above).
INSERT INTO exchange_rates (team, team_points_per_bilt_point, min_exchange, daily_exchange_cap, rent_day_bonus_pct) VALUES
    ('Miami Heat',         4, 1000, 10000, 10),
    ('Dallas Mavericks',   5,  500,  5000, 15),
    ('New York Knicks',    3, 1500, 12000,  5),
    ('Los Angeles Lakers', 6,  600,  6000, 20);

-- One past exchange (Knicks, 2026-12-05), mirrored by the exchange entry in
-- LVA-2003's JSON ledger (exchange_id 1).
INSERT INTO exchange_transactions (id, bilt_member_id, lava_fan_id, team_points_spent, bilt_points_received, created_at) VALUES
    (1, 'BLT-1003', 'LVA-2003', 1500, 500, '2026-12-05T21:14:00Z');
