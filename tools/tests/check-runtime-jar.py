"""Check the remapped Claritas addon without launching or modifying an instance."""
import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZipFile


def require(condition, message):
    if not condition:
        raise ValueError(message)


def verify(path, resources):
    with ZipFile(path) as jar:
        require(jar.testzip() is None, "bad archive CRC")
        meta = json.loads(jar.read("fabric.mod.json"))
        require(meta["id"] == "claritas" and path.name == f"claritas-{meta['version']}.jar", "wrong artifact")
        entries = set(jar.namelist())
        for group in meta["entrypoints"].values():
            for name in group:
                require(name.replace(".", "/") + ".class" in entries, "missing entry point " + name)
        aw = jar.read(meta["accessWidener"]).splitlines()[0].split()
        require(aw[-1] == b"intermediary", "development namespace in runtime access widener")
        n = 0
        for name in meta["mixins"]:
            mix = json.loads(jar.read(name))
            require(mix["refmap"] in entries, "no packaged refmap " + name)
            for variant in ("mixins", "client", "server"):
                for cls in mix.get(variant, []):
                    key = (mix["package"] + "." + cls).replace(".", "/") + ".class"
                    require(key in entries, "missing mixin " + key)
                    n += 1
        for nested in meta.get("jars", []):
            require(nested["file"] in entries, "missing nested library")
        shaders = sorted((resources / "assets/neodymium/shaders").rglob("*"))
        shaders = [p for p in shaders if p.is_file()]
        require(shaders, "no source shaders")
        for source in shaders:
            require(jar.read(source.relative_to(resources).as_posix()) == source.read_bytes(),
                    "shader mismatch: " + str(source))
    print(f"{path.name}: {path.stat().st_size} bytes; {n} mixins; {len(shaders)} matched shaders")
    print("SHA-256", hashlib.sha256(path.read_bytes()).hexdigest())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--archive-local", action="store_true",
                        help="keep this verified runtime and checksum under the repository's dist/")
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[2]
    verify(args.jar, repo / "src/main/resources")
    if args.archive_local:
        source = args.jar.resolve()
        require(source.parent == (repo / "build/libs").resolve(), "archive from build/libs only")
        data = source.read_bytes()
        sha = hashlib.sha256(data).hexdigest()
        dist = repo / "dist"
        dist.mkdir(exist_ok=True)
        outputs = [(dist / source.name, data),
                   (dist / (source.name + ".sha256"), (sha + "  " + source.name + "\n").encode("ascii"))]
        for path, value in outputs:
            require(not path.exists() or path.read_bytes() == value, "refusing to replace " + path.name)
        for path, value in outputs:
            if not path.exists():
                with path.open("xb") as out:
                    out.write(value)
        print("Archived locally:", dist / source.name)
