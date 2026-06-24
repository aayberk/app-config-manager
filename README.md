# App Config Manager

App Config Manager is an IntelliJ IDEA plugin for Spring Boot configuration files. It lists `application.yml`, `application.yaml`, `application.properties`, and `application-{profile}.*` files by module, shows the effective configuration for the active profile, and supports local override files when needed.

## Supported IDEs

The plugin is available for JetBrains IDEs with Java support.

Primary target:

- IntelliJ IDEA 2025.3+

Other Java-capable JetBrains IDEs may work if they provide the required YAML and properties support. IDEs without Java support are not targeted.

## Supported Languages and File Formats

The plugin is designed for Spring Boot application configuration files.

Supported file formats:

- YAML: `.yml`, `.yaml`
- Java properties: `.properties`

Supported Spring Boot file names:

- `application.yml`
- `application.yaml`
- `application.properties`
- `application-{profile}.yml`
- `application-{profile}.yaml`
- `application-{profile}.properties`

Supported configuration patterns:

- `spring.profiles.active` in dotted properties/YAML form
- nested YAML `spring.profiles.active`
- YAML document activation through `spring.config.activate.on-profile`
- legacy YAML document profile activation through `spring.profiles`
- simple YAML scalar values
- simple YAML lists
- YAML `|` and `>` block scalar values
- `.properties` key/value entries

## Features

- Lists IntelliJ modules separately.
- Ignores files under `build`, `out`, `target`, `.gradle`, and `.idea`.
- Reads `spring.profiles.active` from dotted and nested YAML formats.
- Resolves `application-{profile}.yml`, `application-{profile}.yaml`, and `application-{profile}.properties` files according to the active profile.
- Opens a merged view of active config files in the main editor area when a module is selected.
- Opens an App Config editor for a selected config file without changing normal IntelliJ file-opening behavior.
- Highlights overridden values in red and active profile values in green.
- Shows source file, line, and override details in tooltips.
- Supports line edits, additions, and deletions in the merged editor.
- Shows only effective values when local config is enabled; red/green override rows are hidden in local mode.
- Writes merged editor changes to `.idea/app-config-manager/<module>/application-config-manager.yml` as delta overrides when local config is enabled.
- Stores local config as a delta override file, not as a full copy of the effective configuration.
- Updates Spring Boot run configurations for modules with local config enabled:
  - Spring Boot Additional Parameters: `spring.config.additional-location`
  - VM option fallback: `-Dspring.config.additional-location=...`
  - Environment fallback: `SPRING_CONFIG_ADDITIONAL_LOCATION=...`
- Removes plugin-managed run configuration values when local config is disabled.
- Opens transient search with `Cmd+F` / `Ctrl+F`.
- Automatically refreshes the tool window when config files change.
- Preserves YAML lists and `|` / `>` block scalar values in the merged view.

## Run

```bash
./gradlew runIde
```

After the IDE starts, use the **App Configs** tool window on the right side.

## Build

```bash
./gradlew build
```

The project is built against the local `/Applications/IntelliJ IDEA.app` installation and a Java 21 toolchain.

To create the installable plugin ZIP:

```bash
./gradlew buildPlugin
```

The ZIP file is generated under:

```text
build/distributions/
```

## Usage

- Click a module row to open the merged config view for the active profile.
- Expand a module row to see its config files.
- Click a file row to open that file in the App Config editor.
- Open `application*.yml/properties` from the normal Project view to use IntelliJ's standard editor.

## Local Config

The **Use Local Config** switch in the tool window enables or disables local override mode for the selected module.

When local config is enabled, the plugin creates this file under the project:

```text
.idea/app-config-manager/<module>/application-config-manager.yml
```

The file is added directly through `spring.config.additional-location`. Spring Boot loads additional locations after the default project config locations, so these local values can override both `application.yml` and profile-specific files such as `application-dev.yml`.

This is not an application config file intended for Git. It is stored under IntelliJ project metadata and contains only local override values. For example, if the base file contains:

```yaml
server:
  port: 8095
```

and the local file contains:

```yaml
server:
  port: 8200
```

then the module merged view shows `8200` as the effective value, and the plugin updates the run configuration so the application starts with the local override.

When local config is disabled, the plugin asks whether the local file should be deleted. If it is kept, the same local override file can be reused later.

## Limitations

The parser is designed for practical Spring Boot configuration structures. Nested scalar values, properties files, simple YAML lists, and block scalar values are supported. More complex YAML structures, such as list items containing maps, would be better handled by a future SnakeYAML-based parse/render flow.

Spring Boot run configuration integration uses IntelliJ's Spring Boot Additional Parameters API through reflection. VM option and environment variable fallback values are also written for other run configuration types.

## License

MIT License. See [LICENSE](LICENSE).
