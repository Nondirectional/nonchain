#!/usr/bin/env python3
"""Package a clean -Prelease build for local Maven consumption. No publication or credentials."""
from datetime import datetime
from hashlib import sha256
from io import BytesIO
import os
from pathlib import Path
import re
import runpy
from tempfile import TemporaryDirectory
from zipfile import BadZipFile, ZipFile, ZipInfo

modules = runpy.run_path(str(Path(__file__).with_name("verify-modules.py")))
GROUP = modules["GROUP"]
LIBRARIES = modules["LIBRARIES"]


def require(condition, message):
    if not condition:
        raise SystemExit(f"Release check failed: {message}")


def verify_jar(jar, folder, version, classifier):
    """Match each attachment to this module's inputs or generated files, including the embedded POM."""
    inputs = {
        "": folder / "target/classes",
        "-sources": folder / "src/main/java",
        "-javadoc": folder / "target/reports/apidocs",
    }
    root = inputs[classifier]
    require(root.is_dir(), f"missing {root}, run mvn -Prelease clean verify")
    source = {p.relative_to(root).as_posix(): p for p in root.rglob("*") if p.is_file()}
    require(source, f"empty {root}")
    with ZipFile(BytesIO(jar)) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)), f"{folder}{classifier}: duplicate JAR entries")
        expected = set(source) | {"META-INF/MANIFEST.MF"}
        if classifier == "-javadoc":
            title = f"<title>{folder.name} {version} API</title>".encode()
            require("index.html" in source and title in source["index.html"].read_bytes(),
                    f"{folder}: wrong Javadoc title or version")
            package = f"{GROUP}.nonchain.{folder.name.removeprefix('nonchain-')}"
            require("element-list" in source and package in source["element-list"].read_text().splitlines(),
                    f"{folder}: missing Javadoc package")
        else:
            metadata = f"META-INF/maven/{GROUP}/{folder.name}/"
            expected.update({metadata + "pom.xml", metadata + "pom.properties"})
            require(archive.read(metadata + "pom.xml") == (folder / "pom.xml").read_bytes(),
                    f"{folder}{classifier}: stale embedded POM")
            properties = archive.read(metadata + "pom.properties").decode().splitlines()
            require({f"groupId={GROUP}", f"artifactId={folder.name}", f"version={version}"} <= set(properties),
                    f"{folder}{classifier}: wrong coordinates")
        require({n for n in names if not n.endswith("/")} == expected, f"{folder}{classifier}: unexpected JAR contents")
        require(archive.testzip() is None, f"{folder}{classifier}: corrupt JAR")
        for name, path in source.items():
            require(archive.read(name) == path.read_bytes(), f"stale JAR entry for {path}")


def collect(version):
    require(re.fullmatch(r"\d+\.\d+\.\d+", version), "expected a final major.minor.patch version")
    parent = modules["pom"](Path("nonchain-parent"))
    for field in ("url", "licenses/license/name", "licenses/license/url", "developers/developer/id",
                  "scm/url", "scm/connection", "scm/developerConnection"):
        require(parent.findtext(field), f"missing parent metadata: {field}")
    require(parent.findtext("scm/tag") == "v" + version, "SCM tag does not match version")
    files = {}
    for path in [Path("nonchain-parent"), Path("nonchain-bom"), *LIBRARIES.values()]:
        project = modules["pom"](path)
        require(project.findtext("name") and project.findtext("description"), f"{path}: missing project metadata")
        coordinate = f"repository/{GROUP.replace('.', '/')}/{path.name}/{version}/"
        base = path.name + "-" + version
        files[coordinate + base + ".pom"] = (path / "pom.xml").read_bytes()
        if project.findtext("packaging") == "pom":
            continue
        for classifier in ("", "-sources", "-javadoc"):
            name = base + classifier + ".jar"
            jar = path / "target" / name
            require(jar.is_file(), f"missing {jar}, run mvn -Prelease clean verify")
            data = jar.read_bytes()
            verify_jar(data, path, version, classifier)
            files[coordinate + name] = data
    timestamp = parent.findtext("properties/project.build.outputTimestamp")
    require(timestamp, "missing build timestamp")
    return files, timestamp


def checksums(files):
    return "".join(f"{sha256(data).hexdigest()}  {name}\n" for name, data in sorted(files.items())).encode()


def bundle(files, timestamp):
    moment = datetime.strptime(timestamp, "%Y-%m-%dT%H:%M:%SZ").timetuple()[:6]
    result = BytesIO()
    with ZipFile(result, "w") as archive:
        for name, data in sorted({**files, "SHA256SUMS": checksums(files)}.items()):
            entry = ZipInfo(name, date_time=moment)
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data)
    return result.getvalue()


def save(directory, version, content):
    """Identical retries are safe. Never replace a different release under the same version."""
    name = f"nonchain-{version}.zip"
    outputs = {name: content, name + ".sha256": checksums({name: content})}
    directory.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=directory) as staging:
        for filename, data in outputs.items():
            dest = directory / filename
            require(not dest.is_symlink() and (not dest.exists() or dest.read_bytes() == data),
                    f"refusing to replace {dest}")
            (Path(staging) / filename).write_bytes(data)
        for filename, data in outputs.items():
            dest = directory / filename
            try:
                os.link(Path(staging) / filename, dest)
            except FileExistsError:
                require(not dest.is_symlink() and dest.read_bytes() == data, f"conflict at {dest}")
    return directory / name


if __name__ == "__main__":
    os.chdir(Path(__file__).resolve().parents[1])
    try:
        release = modules["declarations"]()
        modules["library_classes"](release)
        artifacts, instant = collect(release)
        output = save(Path("build/releases"), release, bundle(artifacts, instant))
        print(f"Verified {len(artifacts)} Maven files in {output}")
        print(checksums({output.name: output.read_bytes()}).decode(), end="")
    except (BadZipFile, OSError, KeyError, ValueError) as error:
        raise SystemExit(f"Release check failed: {error}") from error
