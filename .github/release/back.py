"""Version codes for releases and for the way back to earlier ones.

Android installs only a file with a higher version code, so every release also carries the two versions
before it, built from their own tags with codes between this release and the next one:
0.1.4 is 10400, the way back from it to 0.1.3 is 10401 and to 0.1.2 is 10402, and 0.1.5 is 10500.
The app (core/Update.kt) and app/build.gradle.kts count the same way.
"""
import json
import re
import subprocess
import sys

STEP = 100
HOW_MANY = 2
NAME = re.compile(r"(\d{1,3})\.(\d{1,2})\.(\d{1,2})")
DATABASE = re.compile(r'SQLiteOpenHelper\(context, "tv\.db", null, (\d+)\)')


def parts(name):
    found = NAME.fullmatch(name)
    if not found:
        raise ValueError(f"Unexpected version {name!r}: the last two numbers must be at most 99")
    return tuple(int(n) for n in found.groups())


def code(name):
    major, minor, patch = parts(name)
    return ((major * 100 + minor) * 100 + patch) * STEP


def earlier(name, tags):
    """The versions to return to, from the newest one; anything that is not a release tag is skipped."""
    names = {t[1:] for t in tags if t.startswith("v") and NAME.fullmatch(t[1:])}
    return sorted((n for n in names if parts(n) < parts(name)), key=parts, reverse=True)[:HOW_MANY]


def database(source):
    """The number of the database in the source of Db.kt."""
    found = DATABASE.findall(source)
    if len(found) != 1:
        raise ValueError("The database number was not found in Db.kt")
    return int(found[0])


def plan(name, tags, database_of):
    """Every earlier version with its code. An older one goes higher, so from each it is still possible to go further back."""
    mine = database_of(None)
    out = []
    for n, version in enumerate(earlier(name, tags), 1):
        number = database_of(version)
        # A version with an older database would not start with the present one, so its file is not made at all.
        out.append({"version": version, "code": code(name) + n, "database": number, "file": number >= mine})
    return out


def _database_of(version):
    path = "app/src/main/java/pl/szybkatv/data/Db.kt"
    if version is None:
        with open(path, encoding="utf-8") as f:
            return database(f.read())
    return database(subprocess.run(["git", "show", f"v{version}:{path}"], check=True, capture_output=True, text=True).stdout)


def main(args):
    """back.py NAME CODE OUT.json, tags on standard input; prints "version code" for every file to build."""
    name, built, out = args
    if int(built) != code(name):
        raise ValueError(f"Version {name} must have the code {code(name)}, not {built}")
    all_ = plan(name, sys.stdin.read().split(), _database_of)
    with open(out, "w", encoding="utf-8") as f:
        json.dump([{k: v for k, v in b.items() if k != "file"} for b in all_], f)
    for b in all_:
        if b["file"]:
            print(b["version"], b["code"])
        else:
            print(f"::warning::No way back to {b['version']}: its database is older", file=sys.stderr)


if __name__ == "__main__":
    main(sys.argv[1:])
