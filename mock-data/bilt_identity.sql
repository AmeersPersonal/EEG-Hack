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
