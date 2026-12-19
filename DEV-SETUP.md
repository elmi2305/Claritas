# Claritas development setup

Use Windows PowerShell with JDK 17. Set `JAVA_HOME` to your JDK, or install
Temurin 17 under Program Files for automatic detection.

```powershell
./dev.ps1 install
./dev.ps1 build
```

The installer downloads the published BTW 3.1.1 development inputs, BTW
mappings and Fabric Tiny Remapper. It prepares the mapped game dependency
locally under `build_BTW/`. The Fabric loader can display the release
artifact's stale 3.1.0 metadata. The game identifies the release as 3.1.1.

`build/libs/claritas-<version>.jar` is the remapped addon.
`build/libs/claritas-<version>-sources.jar` contains the addon source and license
notices. Run `./dev.ps1 run` for a development client or
`./dev.ps1 sources` to generate local game references.

The helper respects `GRADLE_USER_HOME` and defaults to an isolated
`../.gradle-cache`. Keep generated game inputs, decompiled source, local
worlds, logs and screenshots out of version control.
