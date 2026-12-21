"""Offline SQLite checks of Room 5 -> 9 and 12 -> 14, including interrupted upgrades.

Uses the exported Room schemas and actual migration SQL. Device Room migration
tests remain a separate check; this does not start Android or an emulator.
"""
import json
import re
import sqlite3
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
SCHEMAS = ROOT / "androidApp/schemas/com.jerreader.android.data.JerreaderDatabase"


def create_schema(connection, version):
    entities = json.loads((SCHEMAS / f"{version}.json").read_text())["database"]["entities"]
    for entity in entities:
        table = entity["tableName"]
        connection.execute(entity["createSql"].replace("${TABLE_NAME}", table))
        for index in entity.get("indices", []):
            connection.execute(index["createSql"].replace("${TABLE_NAME}", table))
    return entities


def verify_usage_upgrade(source):
    connection = sqlite3.connect(":memory:")
    legacy = create_schema(connection, 12)
    tables = dict(connection.execute("SELECT name, sql FROM sqlite_master"))
    connection.execute(
        "INSERT INTO ai_usage_daily(day,providerId,providerName,model,feature,requests,failures,"
        "estimatedRequests,inputTokens,cachedInputTokens,outputTokens,reasoningTokens) "
        "VALUES ('2026-12-08','p','P','m','translate',1,0,0,100,5,20,2)"
    )
    # One sentinel for each historical table, including learning, reading and
    # per-event usage. Compare every column after both migration and restore.
    original = {}
    for entity in legacy:
        name = entity["tableName"]
        if name != "ai_usage_daily":
            cols = list(connection.execute(f"PRAGMA table_info('{name}')"))
            row = [{"INTEGER": 7, "REAL": 2.5, "TEXT": "before-upgrade", "BLOB": b"old"}[col[2]]
                   if col[3] or col[5] else None for col in cols]
            connection.execute(f"INSERT INTO {name} VALUES ({','.join('?' for _ in row)})", row)
        original[name] = list(connection.execute(f"SELECT * FROM {name}"))
    connection.execute("PRAGMA user_version = 12")
    connection.commit()
    snapshot = sqlite3.connect(":memory:")
    connection.backup(snapshot)
    previous = source.split("val MIGRATION_12_13 =")[1].split("private val MIGRATION_")[0]
    for sql in re.findall(r'db\.execSQL\("([^"\n]+)"\)', previous):
        connection.execute(sql)
    connection.commit()
    version13 = dict(connection.execute("SELECT name, sql FROM sqlite_master"))
    assert set(version13) - set(tables) >= {"learning_receipts", "learning_links"}
    connection.execute("PRAGMA user_version = 13")
    version14 = source.split("val MIGRATION_13_14 =")[1].split("val MIGRATION_12_13")[0]
    parts = version14.split("db.execSQL")
    assert len(parts) == 3

    def strings(block):
        return "".join(re.findall(r'"([^"\n]*)"', block))

    counters = strings(parts[0])
    statements = []
    for block in parts[1:]:
        prefix, suffix = block.split(" + counters")
        statements.append(strings(prefix) + counters + strings(suffix))
    connection.execute("BEGIN")
    connection.execute(statements[0])
    connection.rollback()
    assert version13 == dict(connection.execute("SELECT name, sql FROM sqlite_master"))
    assert connection.execute("PRAGMA user_version").fetchone() == (13,)
    for name, rows in original.items():
        assert list(connection.execute(f"SELECT * FROM {name}")) == rows, name
    connection.execute("BEGIN")
    for sql in statements:
        connection.execute(sql)
    connection.execute("PRAGMA user_version = 14")
    connection.commit()
    current = dict(connection.execute("SELECT name, sql FROM sqlite_master"))
    assert all(current[key] == value for key, value in version13.items())
    assert {key for key, sql in current.items() if key not in version13 and sql} == {
        "ai_usage_event_extra", "ai_usage_day_extra"
    }
    assert connection.execute("SELECT inputTokens, outputTokens FROM ai_usage_daily").fetchone() == (100, 20)
    assert connection.execute("PRAGMA integrity_check").fetchone() == ("ok",)
    assert connection.execute("PRAGMA user_version").fetchone() == (14,)
    for name, rows in original.items():
        assert list(connection.execute(f"SELECT * FROM {name}")) == rows, name
    if (SCHEMAS / "14.json").exists():
        generated = sqlite3.connect(":memory:")
        exported = create_schema(generated, 14)
        before = json.loads((SCHEMAS / "13.json").read_text())["database"]["entities"]
        by_name = {entity["tableName"]: entity for entity in exported}
        assert len(by_name) == len(before) + 2
        for entity in before:
            assert by_name[entity["tableName"]] == entity, entity["tableName"]
        for entity in exported:
            name = entity["tableName"]
            query = f"PRAGMA table_info({name})"
            assert list(connection.execute(query)) == list(generated.execute(query)), name
        print("PASS: generated Room 14 schema matches migrated tables with all Room 13 entities unchanged")
    else:
        print("PENDING: generated Room 14 schema comparison requires the protected Android build")
    restored = sqlite3.connect(":memory:")
    snapshot.backup(restored)
    assert tables == dict(restored.execute("SELECT name, sql FROM sqlite_master"))
    assert restored.execute("PRAGMA user_version").fetchone() == (12,)
    for name, rows in original.items():
        assert list(restored.execute(f"SELECT * FROM {name}")) == rows, name
    print(f"PASS: all columns of {len(original)} legacy tables after interrupted migration, upgrade and restore")
    assert restored.execute("SELECT requests FROM ai_usage_daily").fetchone() == (1,)
    print("PASS: Room 12→14 SQL, interrupted 13→14 rollback, two additive tables and original snapshot")


def main():
    old = sqlite3.connect(":memory:")
    expected = sqlite3.connect(":memory:")
    previous = create_schema(old, 5)
    current = create_schema(expected, 9)
    retained = {}
    for entity in previous:
        table = entity["tableName"]
        columns = list(old.execute(f"PRAGMA table_info(`{table}`)"))
        values = [None if not column[3] else
                  "original" if column[2] == "TEXT" else
                  12.5 if column[2] == "REAL" else 7 for column in columns]
        old.execute(f"INSERT INTO `{table}` VALUES ({','.join('?' for _ in values)})", values)
        retained[table] = ([column[1] for column in columns], values)
    source = (ROOT / "androidApp/src/main/kotlin/com/jerreader/android/data/JerreaderDatabase.kt").read_text()
    verify_usage_upgrade(source)
    for version in range(5, 9):
        marker = f"private val MIGRATION_{version}_{version + 1}"
        block = source.split(marker, 1)[1].split("private val MIGRATION_", 1)[0]
        statements = re.findall(r'db\.execSQL\("([^"\n]+)"\)', block)
        assert statements, f"Missing migration SQL for {version}"
        for statement in statements:
            old.execute(statement)
    for entity in current:
        table = entity["tableName"]
        actual_columns = list(old.execute(f"PRAGMA table_info(`{table}`)"))
        expected_columns = list(expected.execute(f"PRAGMA table_info(`{table}`)"))
        # ALTER TABLE appends new fields; column order is not schema semantics.
        actual = {column[1]: column[2:] for column in actual_columns}
        wanted = {column[1]: column[2:] for column in expected_columns}
        assert actual == wanted, (table, actual, wanted)
        if table in retained:
            columns, values = retained[table]
            selection = ','.join(f'`{name}`' for name in columns)
            assert list(old.execute(f"SELECT {selection} FROM `{table}`").fetchone()) == values
    assert old.execute("SELECT count(*) FROM grammar_notes").fetchone()[0] == 0
    assert old.execute("SELECT reviewJson FROM word_lookup_records").fetchone()[0] is None
    assert old.execute("SELECT practiceJson FROM translation_favorites").fetchone()[0] is None
    assert old.execute("SELECT activityJson FROM books").fetchone()[0] is None
    print("PASS: actual v5→v9 migration SQL matches exported Room columns and preserves all original rows")


if __name__ == "__main__":
    main()
