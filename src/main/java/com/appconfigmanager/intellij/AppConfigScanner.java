package com.appconfigmanager.intellij;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileVisitor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AppConfigScanner {
    private static final Pattern CONFIG_FILE_PATTERN = Pattern.compile(
        "^application(?:-([A-Za-z0-9_.]+))?\\.(?:ya?ml|properties)$",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern PROPERTIES_ACTIVE_PROFILE_PATTERN = Pattern.compile(
        "^\\s*spring\\.profiles\\.active\\s*[:=]\\s*(.+?)\\s*$",
        Pattern.MULTILINE
    );
    private static final Pattern YAML_ACTIVE_PROFILE_PATTERN = Pattern.compile(
        "^\\s*spring\\.profiles\\.active\\s*:\\s*(.+?)\\s*$",
        Pattern.MULTILINE
    );
    private static final Set<String> IGNORED_DIRECTORY_NAMES = Set.of(
        "build",
        "out",
        "target",
        ".gradle",
        ".idea"
    );

    private AppConfigScanner() {
    }

    static List<ModuleConfigFiles> scan(Project project) {
        return ApplicationManager.getApplication().runReadAction((com.intellij.openapi.util.Computable<List<ModuleConfigFiles>>) () -> {
            List<ModuleConfigFiles> result = new ArrayList<>();
            Map<Module, Set<VirtualFile>> filesByModule = scanProjectByOwningModule(project);

            for (Map.Entry<Module, Set<VirtualFile>> entry : filesByModule.entrySet()) {
                Module module = entry.getKey();
                String moduleName = displayModuleName(module, project);
                Set<VirtualFile> filesWithLocalOverrides = new LinkedHashSet<>(entry.getValue());
                VirtualFile localConfigFile = AppConfigLocalConfigService.isLocalConfigEnabled(project, moduleName)
                    ? AppConfigLocalConfigService.localConfigVirtualFile(project, moduleName)
                    : null;
                if (localConfigFile != null) {
                    filesWithLocalOverrides.add(localConfigFile);
                }
                List<ConfigFile> files = toConfigFiles(filesWithLocalOverrides, project);
                if (!files.isEmpty()) {
                    result.add(new ModuleConfigFiles(moduleName, files));
                }
            }

            result.sort(Comparator.comparing(ModuleConfigFiles::moduleName, String.CASE_INSENSITIVE_ORDER));
            return result;
        });
    }

    static String displayModuleName(Module module, Project project) {
        String moduleName = module.getName();
        String projectName = project.getName();
        String displayName = removePrefix(moduleName, projectName + ".");
        displayName = removePrefix(displayName, projectName + ":");
        displayName = removeSuffix(displayName, ".main");
        displayName = removeSuffix(displayName, ":main");
        displayName = removeSuffix(displayName, "-main");
        return displayName.isBlank() ? moduleName : displayName;
    }

    private static String removePrefix(String value, String prefix) {
        return value.startsWith(prefix) ? value.substring(prefix.length()) : value;
    }

    private static String removeSuffix(String value, String suffix) {
        return value.endsWith(suffix) ? value.substring(0, value.length() - suffix.length()) : value;
    }

    static ModuleConfigFiles findModuleForFile(Project project, VirtualFile targetFile) {
        for (ModuleConfigFiles module : scan(project)) {
            for (ConfigFile file : module.files()) {
                if (file.virtualFile().equals(targetFile)) {
                    return module;
                }
            }
        }
        return null;
    }

    private static Map<Module, Set<VirtualFile>> scanProjectByOwningModule(Project project) {
        List<ContentRoot> contentRoots = contentRoots(project);
        Map<VirtualFile, OwnedConfigFile> ownedFiles = new HashMap<>();

        for (ContentRoot contentRoot : contentRoots) {
            VfsUtilCore.visitChildrenRecursively(contentRoot.root(), new VirtualFileVisitor<>() {
                @Override
                public boolean visitFile(VirtualFile file) {
                    if (file.isDirectory() && IGNORED_DIRECTORY_NAMES.contains(file.getName())) {
                        return false;
                    }
                    if (!file.isDirectory() && isApplicationConfigFile(file.getName())) {
                        rememberMostSpecificOwner(ownedFiles, file, contentRoot);
                    }
                    return true;
                }
            });
        }

        Map<Module, Set<VirtualFile>> filesByModule = new HashMap<>();
        for (OwnedConfigFile ownedFile : ownedFiles.values()) {
            filesByModule
                .computeIfAbsent(ownedFile.owner().module(), ignored -> new LinkedHashSet<>())
                .add(ownedFile.file());
        }
        return filesByModule;
    }

    private static List<ContentRoot> contentRoots(Project project) {
        List<ContentRoot> roots = new ArrayList<>();
        for (Module module : ModuleManager.getInstance(project).getModules()) {
            for (VirtualFile root : ModuleRootManager.getInstance(module).getContentRoots()) {
                roots.add(new ContentRoot(module, root));
            }
        }
        return roots;
    }

    private static void rememberMostSpecificOwner(
        Map<VirtualFile, OwnedConfigFile> ownedFiles,
        VirtualFile file,
        ContentRoot candidateOwner
    ) {
        OwnedConfigFile current = ownedFiles.get(file);
        if (current == null || candidateOwner.root().getPath().length() > current.owner().root().getPath().length()) {
            ownedFiles.put(file, new OwnedConfigFile(file, candidateOwner));
        }
    }

    private static List<ConfigFile> toConfigFiles(Set<VirtualFile> uniqueFiles, Project project) {
        Set<String> activeProfiles = collectActiveProfiles(uniqueFiles);
        return uniqueFiles.stream()
            .map(file -> toConfigFile(file, project, activeProfiles))
            .sorted(Comparator.comparing(ConfigFile::relativePath, String.CASE_INSENSITIVE_ORDER))
            .toList();
    }

    private static boolean isApplicationConfigFile(String fileName) {
        return CONFIG_FILE_PATTERN.matcher(fileName).matches();
    }

    private static ConfigFile toConfigFile(VirtualFile file, Project project, Set<String> activeProfiles) {
        boolean localConfigFile = AppConfigLocalConfigService.isLocalConfigFile(file);
        String profileName = localConfigFile ? null : profileName(file.getName());
        boolean activeProfileFile = profileName != null && activeProfiles.contains(profileName.toLowerCase(Locale.ROOT));
        String relativePath = relativePath(file, project);
        return new ConfigFile(
            file.getName(),
            relativePath,
            profileName,
            List.copyOf(activeProfiles),
            activeProfileFile,
            localConfigFile,
            file
        );
    }

    private static String relativePath(VirtualFile file, Project project) {
        String basePath = project.getBasePath();
        String filePath = file.getPath();
        if (basePath != null && filePath.startsWith(basePath + "/")) {
            return filePath.substring(basePath.length() + 1);
        }
        return filePath;
    }

    private static Set<String> collectActiveProfiles(Collection<VirtualFile> files) {
        Set<String> activeProfiles = new LinkedHashSet<>();
        for (VirtualFile file : files) {
            if (profileName(file.getName()) != null) {
                continue;
            }
            extractActiveProfiles(readText(file)).stream()
                .map(profile -> profile.toLowerCase(Locale.ROOT))
                .forEach(activeProfiles::add);
        }
        return activeProfiles;
    }

    private static String readText(VirtualFile file) {
        try {
            Document document = FileDocumentManager.getInstance().getDocument(file);
            if (document != null) {
                return document.getText();
            }
            return VfsUtilCore.loadText(file);
        } catch (Exception ignored) {
            return "";
        }
    }

    private static List<String> extractActiveProfiles(String text) {
        Set<String> profiles = new LinkedHashSet<>();
        collectProfiles(PROPERTIES_ACTIVE_PROFILE_PATTERN.matcher(text), profiles);
        collectProfiles(YAML_ACTIVE_PROFILE_PATTERN.matcher(text), profiles);
        collectNestedYamlActiveProfiles(text, profiles);
        return List.copyOf(profiles);
    }

    private static void collectNestedYamlActiveProfiles(String text, Set<String> profiles) {
        List<PathPart> stack = new ArrayList<>();
        String[] lines = text.split("\\R", -1);

        for (String line : lines) {
            String withoutComment = stripYamlComment(line);
            if (withoutComment.trim().isEmpty() || withoutComment.trim().startsWith("-")) {
                continue;
            }

            int indent = countLeadingSpaces(withoutComment);
            String trimmed = withoutComment.trim();
            int colonIndex = trimmed.indexOf(':');
            if (colonIndex <= 0) {
                continue;
            }

            String keyPart = trimmed.substring(0, colonIndex).trim();
            String valuePart = trimmed.substring(colonIndex + 1).trim();
            while (!stack.isEmpty() && stack.get(stack.size() - 1).indent() >= indent) {
                stack.remove(stack.size() - 1);
            }

            if (valuePart.isEmpty()) {
                stack.add(new PathPart(indent, keyPart));
            } else if ("spring.profiles.active".equals(fullKey(stack, keyPart))) {
                collectProfiles(valuePart, profiles);
            }
        }
    }

    private static void collectProfiles(Matcher matcher, Set<String> profiles) {
        while (matcher.find()) {
            String value = stripInlineComment(matcher.group(1));
            collectProfiles(value, profiles);
        }
    }

    private static void collectProfiles(String value, Set<String> profiles) {
        String normalizedValue = unquote(stripInlineComment(value))
            .replace("[", "")
            .replace("]", "");
        for (String profile : normalizedValue.split(",")) {
            String normalized = unquote(profile.trim());
            if (!normalized.isEmpty()) {
                profiles.add(normalized);
            }
        }
    }

    private static String stripInlineComment(String value) {
        int hashIndex = value.indexOf('#');
        return hashIndex >= 0 ? value.substring(0, hashIndex).trim() : value.trim();
    }

    private static String stripYamlComment(String line) {
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        for (int index = 0; index < line.length(); index++) {
            char character = line.charAt(index);
            if (character == '\'' && !inDoubleQuote) {
                inSingleQuote = !inSingleQuote;
            } else if (character == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
            } else if (character == '#' && !inSingleQuote && !inDoubleQuote) {
                return line.substring(0, index);
            }
        }
        return line;
    }

    private static int countLeadingSpaces(String value) {
        int count = 0;
        while (count < value.length() && value.charAt(count) == ' ') {
            count++;
        }
        return count;
    }

    private static String fullKey(List<PathPart> stack, String leafKey) {
        List<String> parts = new ArrayList<>();
        for (PathPart pathPart : stack) {
            parts.add(pathPart.key());
        }
        parts.add(leafKey);
        return String.join(".", parts);
    }

    private static String unquote(String value) {
        if (value.length() >= 2
            && ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static String profileName(String fileName) {
        Matcher matcher = CONFIG_FILE_PATTERN.matcher(fileName);
        if (!matcher.matches()) {
            return null;
        }
        return matcher.group(1);
    }

    record ModuleConfigFiles(String moduleName, List<ConfigFile> files) {
    }

    private record ContentRoot(Module module, VirtualFile root) {
    }

    private record OwnedConfigFile(VirtualFile file, ContentRoot owner) {
    }

    private record PathPart(int indent, String key) {
    }

    record ConfigFile(
        String fileName,
        String relativePath,
        String profileName,
        List<String> activeProfiles,
        boolean isActiveProfileFile,
        boolean isLocalConfigFile,
        VirtualFile virtualFile
    ) {
    }
}
