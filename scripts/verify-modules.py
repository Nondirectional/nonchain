#!/usr/bin/env python3
"""Check the repository's Maven declarations and compiled Java 21 libraries after clean verify."""
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
from zipfile import ZipFile

GROUP = "io.github.nondirectional"
PACKAGE = GROUP + ".nonchain."
EDGES = {
    "core": set(),
    "model": {"core"},
    "workflow": {"core"},
    "document": {"core"},
    "agent": {"core", "model"},
    "rag": {"model"},
    "testkit": {"model"},
    "openai": {"model"},
    "jtokkit": {"model"},
    "jdbc": {"agent"},
    "elasticsearch": {"rag"},
}
FOLDERS = {"openai": "providers", "jtokkit": "integrations", "jdbc": "integrations",
           "elasticsearch": "integrations"}
LIBRARIES = {name: Path(FOLDERS.get(name, "")) / ("nonchain-" + name) for name in EDGES}
APPLICATIONS = {"model-only", "quickstarts", "integration-tests"}
QUICKSTARTS = {"model": {"model"}, "agent": {"agent"}, "openai": {"openai"},
               "workflow": {"workflow"}, "rag": {"document", "rag"}}
EXAMPLE_GROUP = GROUP + ".examples"

# A build-time dependency also has to be in the right module, even when no class uses it yet.
JACKSON = "com.fasterxml.jackson.core:jackson-core"
DATABIND = "com.fasterxml.jackson.core:jackson-databind"
EXTERNAL = {
    "model": {JACKSON},
    "agent": {JACKSON},
    "jtokkit": {JACKSON, "com.knuddels:jtokkit"},
    "elasticsearch": {JACKSON, DATABIND},
    "openai": {JACKSON, DATABIND, "com.openai:openai-java-core", "com.openai:openai-java-client-okhttp",
               "com.squareup.okhttp3:okhttp", "com.squareup.okio:okio-jvm"},
    "document": {"org.commonmark:commonmark", "org.jsoup:jsoup",
                 "org.apache.pdfbox:pdfbox", "org.apache.poi:poi-ooxml"},
}
IMPLEMENTATION = {
    "jtokkit": ("com.knuddels.jtokkit.",),
    "openai": ("com.openai.", "okhttp3.", "okio."),
    "document": ("org.commonmark.", "org.jsoup.", "org.apache.pdfbox.", "org.apache.poi.",
                 "org.openxmlformats.schemas."),
}


def require(condition, message):
    if not condition:
        raise SystemExit("Module check failed: " + message)


def pom(path, parent_path=Path("nonchain-parent")):
    root = ET.parse(path / "pom.xml").getroot()
    for node in root.iter():
        node.tag = node.tag.split("}")[-1]
    require(not root.findall("profiles/profile/modules"), f"{path}: conditional module set")
    require(not root.findall("profiles/profile/dependencies"), f"{path}: conditional library dependencies")
    require(not root.findall("profiles/profile/dependencyManagement"), f"{path}: conditional dependency management")
    for flag in ("maven.install.skip", "maven.deploy.skip"):
        require(root.find("profiles/profile/properties/" + flag) is None, f"{path.name}: conditional publication")
    # An explicit plugin or execution configuration takes precedence over the skip properties.
    for plugin in root.iter("plugin"):
        if plugin.findtext("artifactId") in ("maven-install-plugin", "maven-deploy-plugin"):
            require(plugin.find(".//skip") is None, f"{path.name}: use only project properties for publication")
    if root.find("parent") is not None:
        local_parent = path / root.findtext("parent/relativePath", "../pom.xml")
        require(local_parent.resolve() == (parent_path / "pom.xml").resolve(), f"{path.name}: local parent")
    return root


def exact(actual, expected, label):
    values = set(actual)
    require(len(actual) == len(values) and values == expected,
            f"{label}: expected {sorted(expected)}, got {sorted(actual)}")


def artifact(node):
    return node.findtext("groupId", "") + ":" + node.findtext("artifactId", "")


def compile_jar(dep):
    return (dep.findtext("scope", "compile") == "compile" and dep.findtext("type", "jar") == "jar"
            and dep.find("classifier") is None and dep.find("exclusions") is None)


def check_parent(project, name, version):
    parent = project.find("parent")
    require(project.findtext("artifactId") == name and project.findtext("groupId", GROUP) == GROUP
            and project.findtext("version", version) == version, f"{name}: artifact coordinates")
    require(parent is not None and artifact(parent) == GROUP + ":nonchain-parent"
            and parent.findtext("version") == version, f"{name}: parent")


def check_installation(project, parent=None):
    name = project.findtext("artifactId")
    install = "properties/maven.install.skip"
    deploy = "properties/maven.deploy.skip"
    # The parent is checked first. A child may inherit these settings or repeat them.
    require(project.findtext(install, "false") == "false", f"{name}: local installation must be enabled")
    inherited = parent.findtext(deploy) if parent is not None else None
    require(project.findtext(deploy, inherited) == "true", f"{name}: deployment must be disabled")


def check_example(project, name, parent, libraries):
    for flag in ("maven.install.skip", "maven.deploy.skip"):
        prop = "properties/" + flag
        inherited = parent.findtext(prop) if parent is not None else None
        require(project.findtext(prop, inherited) == "true", f"{name}: example must not publish")
    deps = [d for d in project.findall("dependencies/dependency") if d.findtext("scope") != "test"]
    exact([artifact(d) for d in deps], {GROUP + ":nonchain-" + lib for lib in libraries}, f"{name} dependencies")
    for dep in deps:
        require(compile_jar(dep) and dep.find("version") is None, f"{name}: require BOM-managed JARs")


def check_applications(version, parent):
    for name in sorted(APPLICATIONS):
        path = Path("examples") / name
        app = pom(path)
        integrated = name == "integration-tests"
        if integrated:
            require(app.find("parent") is not None and artifact(app.find("parent")) == GROUP + ":nonchain-parent"
                    and app.findtext("parent/version") == version, f"{name}: parent")
        else:
            require(app.find("parent") is None, f"{name}: expected standalone consumer")
        require(artifact(app) == EXAMPLE_GROUP + ":" + name
                and app.findtext("version", version if integrated else None) == version, f"{name}: coordinates")
        check_example(app, name, parent if integrated else None, {"model"} if name == "model-only" else set())
        managed = app.findall("dependencyManagement/dependencies/dependency")
        expected = version if name == "model-only" else "${project.version}"
        require(len(managed) == 1 and artifact(managed[0]) == GROUP + ":nonchain-bom"
                and managed[0].findtext("version") == expected and managed[0].findtext("type") == "pom"
                and managed[0].findtext("scope") == "import" and managed[0].find("classifier") is None
                and managed[0].find("exclusions") is None, f"{name}: expected BOM")
        if name != "quickstarts":
            require(app.find("modules") is None and app.findtext("packaging", "jar") == "jar",
                    f"{name}: expected leaf application")
            continue
        require(app.findtext("packaging") == "pom", "quickstarts: parent")
        exact([m.text for m in app.findall("modules/module")], set(QUICKSTARTS), "quickstart modules")
        for folder, libraries in QUICKSTARTS.items():
            child = pom(path / folder, path)
            label = "quickstart-" + folder
            require(child.find("parent") is not None and artifact(child.find("parent")) == artifact(app)
                    and child.findtext("parent/version") == version and child.findtext("artifactId") == label
                    and child.findtext("groupId", EXAMPLE_GROUP) == EXAMPLE_GROUP
                    and child.findtext("version", version) == version, f"{label}: coordinates")
            require(child.find("dependencyManagement") is None and child.find("modules") is None
                    and child.findtext("packaging", "jar") == "jar", f"{label}: expected leaf application")
            check_example(child, label, app, libraries)


def declarations():
    root = pom(Path("."))
    parent = pom(Path("nonchain-parent"))
    version = parent.findtext("version")
    require(version and parent.findtext("properties/maven.compiler.release") == "21", "Java 21 required")
    for project, name in [(root, "nonchain-reactor"), (parent, "nonchain-parent")]:
        require(artifact(project) == GROUP + ":" + name and project.findtext("version") == version
                and project.findtext("packaging") == "pom", f"{name}: coordinates")
        require(project.find("dependencies") is None and project.find("parent") is None
                and project.find("dependencyManagement") is None, f"{name}: inheritance")
    require(root.findtext("properties/maven.install.skip") == "true"
            and root.findtext("properties/maven.deploy.skip") == "true", "root must not publish")
    check_installation(parent)
    exact([m.text for m in root.findall("modules/module")], {"nonchain-parent"}, "root modules")
    modules = {"../" + path.as_posix() for path in LIBRARIES.values()} | {"../nonchain-bom"}
    modules.update("../examples/" + name for name in APPLICATIONS)
    exact([m.text for m in parent.findall("modules/module")], modules, "parent modules")
    check_applications(version, parent)

    bom = pom(Path("nonchain-bom"))
    check_parent(bom, "nonchain-bom", version)
    check_installation(bom, parent)
    require(bom.findtext("packaging") == "pom" and bom.find("dependencies") is None
            and bom.find("modules") is None, "BOM must only manage")
    managed = bom.findall("dependencyManagement/dependencies/dependency")
    exact([artifact(d) for d in managed], {GROUP + ":" + path.name for path in LIBRARIES.values()}, "BOM")
    for dep in managed:
        require(compile_jar(dep) and dep.findtext("version") == "${project.version}"
                and dep.findtext("optional", "false") == "false", "BOM entry " + artifact(dep))

    for name, path in LIBRARIES.items():
        project = pom(path)
        check_parent(project, path.name, version)
        check_installation(project, parent)
        require(project.findtext("packaging", "jar") == "jar" and project.find("modules") is None,
                f"{name}: expected a library")
        deps = [d for d in project.findall("dependencies/dependency") if d.findtext("scope") != "test"]
        internal = {GROUP + ":nonchain-" + lib for lib in EDGES[name]}
        exact([artifact(d) for d in deps], internal | EXTERNAL.get(name, set()), f"{name} dependencies")
        for dep in deps:
            key = artifact(dep)
            require(compile_jar(dep), f"{name}: expected compile JAR for {key}")
            optional = name == "document" and key not in internal
            require(dep.findtext("optional", "false") == str(optional).lower(), f"{name}: optionality of {key}")
            if key in internal:
                require(dep.findtext("version") == "${project.version}", f"{name}: inconsistent version for {key}")
    return version


def library_classes(version):
    classes = {}
    jars = []
    for name, path in LIBRARIES.items():
        jar = path / "target" / f"{path.name}-{version}.jar"
        require(jar.is_file(), f"missing {jar}, run mvn clean verify first")
        jars.append(str(jar))
        with ZipFile(jar) as archive:
            entries = [entry for entry in archive.namelist() if entry.endswith(".class")]
            require(entries, f"{name}: empty library")
            for entry in entries:
                cls = entry[:-6].replace("/", ".")
                require(cls.startswith(PACKAGE + name + ".") and cls not in classes, f"{name}: unexpected {cls}")
                header = archive.read(entry)[:8]
                require(header == b"\xca\xfe\xba\xbe\x00\x00\x00\x41", f"{cls}: expected Java 21 without preview")
                classes[cls] = name
    return classes, jars


def external_allowed(name, target, public):
    if public:
        # The adapter supports injection of an existing SDK client.
        return name == "openai" and target == "com.openai.client.OpenAIClient"
    if target.startswith("com.fasterxml.jackson.core."):
        return JACKSON in EXTERNAL.get(name, ())
    if target.startswith("com.fasterxml.jackson.databind."):
        return DATABIND in EXTERNAL.get(name, ())
    return target.startswith(IMPLEMENTATION.get(name, ()))


def references(classes, jars, public):
    # Supply all project JARs together. External types are classified by name, even without an SDK installed.
    kind = "public API" if public else "bytecode"
    command = ["jdeps", "--multi-release", "21", "-verbose:class", "-filter:none"]
    if public:
        command.append("--api-only")
    output = subprocess.check_output(command + jars, text=True)
    checked = set()
    count = 0
    for line in output.splitlines():
        match = re.fullmatch(r"\s+(\S+)\s+->\s+(\S+)\s+(.+)", line)
        if not match:
            continue
        source, target, location = match.groups()
        require(source in classes, f"{kind}: unknown source {source}")
        name = classes[source]
        checked.add(name)
        count += 1
        if location.startswith("java."):
            continue
        if target.startswith(PACKAGE):
            allowed = target in classes and (classes[target] == name or classes[target] in EDGES[name])
        else:
            allowed = external_allowed(name, target, public)
        require(allowed, f"{kind}: {source} -> {target}")
    require(checked == set(LIBRARIES), f"{kind}: no references checked for {sorted(set(LIBRARIES) - checked)}")
    print(f"{kind}: checked {count} class references")


if __name__ == "__main__":
    os.chdir(Path(__file__).resolve().parents[1])
    release = declarations()
    libraries, archives = library_classes(release)
    print(f"{release}: checked parent, BOM, {len(archives)} JARs and {len(libraries)} classes")
    references(libraries, archives, public=True)
    references(libraries, archives, public=False)
