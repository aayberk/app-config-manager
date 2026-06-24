package com.appconfigmanager.intellij;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class AppConfigLocalConfigService {
    private static final String LOCAL_FILE_NAME = "application-config-manager.yml";

    private AppConfigLocalConfigService() {
    }

    static boolean isLocalConfigFile(VirtualFile file) {
        return isManagedLocalConfigPath(file.getPath());
    }

    static boolean isManagedLocalConfigPath(String path) {
        String normalized = path.replace('\\', '/').toLowerCase();
        String fileName = normalized.substring(normalized.lastIndexOf('/') + 1);
        return normalized.contains("/.idea/app-config-manager/") && fileName.equals(LOCAL_FILE_NAME);
    }

    static AppConfigScanner.ConfigFile localConfigFile(AppConfigScanner.ModuleConfigFiles module) {
        return module.files().stream()
            .filter(AppConfigScanner.ConfigFile::isLocalConfigFile)
            .findFirst()
            .orElse(null);
    }

    static VirtualFile createLocalConfig(Project project, AppConfigScanner.ModuleConfigFiles module) {
        try {
            Files.createDirectories(localConfigDirectory(project, module.moduleName()));
            return WriteCommandAction.writeCommandAction(project).compute(() -> {
                VirtualFile directory = LocalFileSystem.getInstance()
                    .refreshAndFindFileByPath(localConfigDirectory(project, module.moduleName()).toString());
                if (directory == null) {
                    throw new IllegalStateException("Local config storage is not available.");
                }

                VirtualFile existingFile = directory.findChild(LOCAL_FILE_NAME);
                if (existingFile != null) {
                    compactLocalConfig(module, existingFile);
                    setLocalConfigEnabled(project, module.moduleName(), true);
                    return existingFile;
                }

                VirtualFile localFile = directory.findChild(LOCAL_FILE_NAME);
                if (localFile == null) {
                    localFile = directory.createChildData(AppConfigLocalConfigService.class, LOCAL_FILE_NAME);
                }
                var document = FileDocumentManager.getInstance().getDocument(localFile);
                if (document == null) {
                    throw new IllegalStateException("Document not available for " + localFile.getPath());
                }
                document.setText("");
                FileDocumentManager.getInstance().saveDocument(document);
                setLocalConfigEnabled(project, module.moduleName(), true);
                return localFile;
            });
        } catch (IOException exception) {
            throw new IllegalStateException("Could not create local config: " + exception.getMessage(), exception);
        }
    }

    static void disableLocalConfig(Project project, String moduleName, boolean deleteFile) {
        WriteCommandAction.runWriteCommandAction(project, () -> {
            VirtualFile localFile = localConfigVirtualFile(project, moduleName);
            if (deleteFile && localFile != null) {
                try {
                    localFile.delete(AppConfigLocalConfigService.class);
                } catch (IOException exception) {
                    throw new IllegalStateException("Could not delete local config: " + exception.getMessage(), exception);
                }
            }
            setLocalConfigEnabled(project, moduleName, false);
        });
    }

    static boolean isLocalConfigEnabled(Project project, String moduleName) {
        return localConfigVirtualFile(project, moduleName) != null
            && PropertiesComponent.getInstance(project).getBoolean(localConfigEnabledKey(moduleName), true);
    }

    static VirtualFile localConfigVirtualFile(Project project, String moduleName) {
        Path path = localConfigPath(project, moduleName);
        if (!Files.exists(path)) {
            return null;
        }
        return LocalFileSystem.getInstance().refreshAndFindFileByPath(path.toString());
    }

    static String localConfigPathText(Project project, String moduleName) {
        return localConfigPath(project, moduleName).toString();
    }

    static String localConfigUri(Project project, String moduleName) {
        return localConfigPath(project, moduleName).toUri().toString();
    }

    private static Path localConfigPath(Project project, String moduleName) {
        return localConfigDirectory(project, moduleName).resolve(LOCAL_FILE_NAME);
    }

    private static Path localConfigDirectory(Project project, String moduleName) {
        String basePath = project.getBasePath();
        if (basePath == null) {
            throw new IllegalStateException("Project base path is not available.");
        }
        return Path.of(basePath, ".idea", "app-config-manager", sanitize(moduleName));
    }

    private static String sanitize(String value) {
        String sanitized = value.replaceAll("[^A-Za-z0-9_.-]", "_");
        return sanitized.isBlank() ? "default" : sanitized;
    }

    private static void setLocalConfigEnabled(Project project, String moduleName, boolean enabled) {
        PropertiesComponent.getInstance(project).setValue(localConfigEnabledKey(moduleName), enabled, true);
    }

    private static String localConfigEnabledKey(String moduleName) {
        return "appConfigManager.localConfig.enabled." + sanitize(moduleName);
    }

    static String renderLocalYaml(Map<String, String> valuesByKey) {
        MergedNode root = new MergedNode();
        for (Map.Entry<String, String> entry : valuesByKey.entrySet()) {
            addValue(root, entry.getKey(), entry.getValue());
        }

        StringBuilder output = new StringBuilder();
        appendNode(output, root, 0);
        return output.toString();
    }

    private static void compactLocalConfig(AppConfigScanner.ModuleConfigFiles module, VirtualFile localFile) {
        var document = FileDocumentManager.getInstance().getDocument(localFile);
        if (document == null) {
            throw new IllegalStateException("Document not available for " + localFile.getPath());
        }

        Map<String, String> baseValues = effectiveValues(withoutLocalConfig(module));
        Map<String, String> localValues = AppConfigValueResolver.parseYamlValues(document.getText());
        Map<String, String> localOverrides = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : localValues.entrySet()) {
            if (!Objects.equals(entry.getValue(), baseValues.get(entry.getKey()))) {
                localOverrides.put(entry.getKey(), entry.getValue());
            }
        }

        String compactedText = renderLocalYaml(localOverrides);
        if (!compactedText.equals(document.getText())) {
            document.setText(compactedText);
            FileDocumentManager.getInstance().saveDocument(document);
        }
    }

    private static Map<String, String> effectiveValues(AppConfigScanner.ModuleConfigFiles module) {
        Map<String, String> valuesByKey = new LinkedHashMap<>();
        for (AppConfigValueResolver.EffectiveValue effectiveValue : AppConfigValueResolver.resolve(module).effectiveValues()) {
            valuesByKey.put(effectiveValue.key(), effectiveValue.winner().value());
        }
        return valuesByKey;
    }

    private static AppConfigScanner.ModuleConfigFiles withoutLocalConfig(AppConfigScanner.ModuleConfigFiles module) {
        return new AppConfigScanner.ModuleConfigFiles(
            module.moduleName(),
            module.files().stream()
                .filter(file -> !file.isLocalConfigFile())
                .toList()
        );
    }

    private static void addValue(MergedNode root, String key, String value) {
        String[] parts = key.split("\\.");
        MergedNode node = root;
        for (String part : parts) {
            node = node.children.computeIfAbsent(part, ignored -> new MergedNode());
        }
        node.value = value;
    }

    private static void appendNode(StringBuilder output, MergedNode node, int indent) {
        List<Map.Entry<String, MergedNode>> entries = new ArrayList<>(node.children.entrySet());
        entries.sort(Comparator.comparing(Map.Entry::getKey, String.CASE_INSENSITIVE_ORDER));
        for (Map.Entry<String, MergedNode> entry : entries) {
            String padding = " ".repeat(indent);
            MergedNode child = entry.getValue();
            if (child.value == null) {
                output.append(padding).append(entry.getKey()).append(":\n");
                appendNode(output, child, indent + 2);
            } else {
                output.append(padding).append(formatYamlEntry(entry.getKey(), child.value, indent));
            }
        }
    }

    private static String formatYamlEntry(String key, String value, int indent) {
        if (isBlockScalar(value)) {
            return formatBlockScalarEntry(key, value, indent);
        }
        if (!isInlineList(value)) {
            return key + ": " + formatYamlValue(value) + "\n";
        }

        String padding = " ".repeat(indent + 2);
        StringBuilder output = new StringBuilder(key).append(":\n");
        for (String item : inlineListItems(value)) {
            output.append(padding)
                .append("- ")
                .append(formatYamlValue(item))
                .append("\n");
        }
        return output.toString();
    }

    private static String formatYamlValue(String value) {
        if (isInlineList(value)) {
            return value;
        }
        if (value.isBlank()
            || value.contains(":")
            || value.contains("#")
            || value.startsWith("{")
            || value.startsWith("[")
            || value.equalsIgnoreCase("null")) {
            return "\"" + value.replace("\"", "\\\"") + "\"";
        }
        return value;
    }

    private static boolean isBlockScalar(String value) {
        return value.startsWith("|\n")
            || value.startsWith(">\n")
            || (value.length() > 1 && (value.charAt(0) == '|' || value.charAt(0) == '>') && value.charAt(1) != ' ');
    }

    private static String formatBlockScalarEntry(String key, String value, int indent) {
        String[] parts = value.split("\\R", -1);
        String marker = parts.length == 0 || parts[0].isBlank() ? "|" : parts[0].trim();
        String padding = " ".repeat(indent + 2);
        StringBuilder output = new StringBuilder(key).append(": ").append(marker).append("\n");
        for (int index = 1; index < parts.length; index++) {
            output.append(padding).append(parts[index]).append("\n");
        }
        return output.toString();
    }

    private static boolean isInlineList(String value) {
        return value.startsWith("[") && value.endsWith("]");
    }

    private static List<String> inlineListItems(String value) {
        String body = value.substring(1, value.length() - 1).trim();
        if (body.isEmpty()) {
            return List.of();
        }
        return List.of(body.split("\\s*,\\s*"));
    }

    private static final class MergedNode {
        private final Map<String, MergedNode> children = new LinkedHashMap<>();
        private String value;
    }
}
