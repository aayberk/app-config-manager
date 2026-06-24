package com.appconfigmanager.intellij;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.VfsUtilCore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class AppConfigValueResolver {
    private AppConfigValueResolver() {
    }

    static ResolvedConfig resolve(AppConfigScanner.ModuleConfigFiles module) {
        Set<String> activeProfiles = module.files().stream()
            .flatMap(file -> file.activeProfiles().stream())
            .map(profile -> profile.toLowerCase(Locale.ROOT))
            .collect(LinkedHashSet::new, Set::add, Set::addAll);

        List<ValueCandidate> allValues = new ArrayList<>();
        int order = 0;
        for (AppConfigScanner.ConfigFile file : orderedFiles(module.files())) {
            String text = readText(file);
            if (isYaml(file.fileName())) {
                for (YamlDocument document : parseYamlDocuments(file, text)) {
                    boolean fileApplies = file.profileName() == null
                        || activeProfiles.contains(file.profileName().toLowerCase(Locale.ROOT));
                    boolean documentApplies = document.profileExpression() == null
                        || matchesAnyProfile(document.profileExpression(), activeProfiles);
                    boolean used = fileApplies && documentApplies;
                    for (ParsedValue value : document.values()) {
                        if (isSpringProfileActivationKey(value.key())) {
                            continue;
                        }
                        allValues.add(new ValueCandidate(
                            value.key(),
                            value.value(),
                            file.relativePath(),
                            sourceLabel(file, document),
                            profileLabel(file, document),
                            value.lineNumber(),
                            order++,
                            used
                        ));
                    }
                }
            } else if (isProperties(file.fileName())) {
                boolean fileApplies = file.profileName() == null
                    || activeProfiles.contains(file.profileName().toLowerCase(Locale.ROOT));
                for (ParsedValue value : parseProperties(file, text)) {
                    if ("spring.profiles.active".equals(value.key())) {
                        continue;
                    }
                    allValues.add(new ValueCandidate(
                        value.key(),
                        value.value(),
                        file.relativePath(),
                        sourceLabel(file, null),
                        file.profileName() == null ? "base" : file.profileName(),
                        value.lineNumber(),
                        order++,
                        fileApplies
                    ));
                }
            }
        }

        Map<String, List<ValueCandidate>> usedValuesByKey = new LinkedHashMap<>();
        for (ValueCandidate value : allValues) {
            if (value.used()) {
                usedValuesByKey.computeIfAbsent(value.key(), ignored -> new ArrayList<>()).add(value);
            }
        }

        List<EffectiveValue> effectiveValues = new ArrayList<>();
        for (Map.Entry<String, List<ValueCandidate>> entry : usedValuesByKey.entrySet()) {
            List<ValueCandidate> values = entry.getValue();
            ValueCandidate winner = values.get(values.size() - 1);
            List<ValueCandidate> overridden = values.subList(0, values.size() - 1);
            effectiveValues.add(new EffectiveValue(entry.getKey(), winner, List.copyOf(overridden)));
        }
        effectiveValues.sort(Comparator.comparing(EffectiveValue::key, String.CASE_INSENSITIVE_ORDER));

        return new ResolvedConfig(List.copyOf(activeProfiles), effectiveValues, List.copyOf(allValues));
    }

    private static List<AppConfigScanner.ConfigFile> orderedFiles(List<AppConfigScanner.ConfigFile> files) {
        return files.stream()
            .sorted(Comparator
                .comparing(AppConfigScanner.ConfigFile::isLocalConfigFile)
                .thenComparing((AppConfigScanner.ConfigFile file) -> file.profileName() != null)
                .thenComparing(AppConfigScanner.ConfigFile::relativePath, String.CASE_INSENSITIVE_ORDER))
            .toList();
    }

    static Map<String, String> parseYamlValues(String text) {
        Map<String, String> valuesByKey = new LinkedHashMap<>();
        for (YamlDocument document : parseYamlDocuments(null, text)) {
            for (ParsedValue value : document.values()) {
                if (!isSpringProfileActivationKey(value.key())) {
                    valuesByKey.put(value.key(), value.value());
                }
            }
        }
        return valuesByKey;
    }

    private static boolean isYaml(String fileName) {
        String normalized = fileName.toLowerCase(Locale.ROOT);
        return normalized.endsWith(".yml") || normalized.endsWith(".yaml");
    }

    private static boolean isProperties(String fileName) {
        return fileName.toLowerCase(Locale.ROOT).endsWith(".properties");
    }

    private static String readText(AppConfigScanner.ConfigFile file) {
        try {
            if (file.isLocalConfigFile()) {
                file.virtualFile().refresh(false, false);
                return VfsUtilCore.loadText(file.virtualFile());
            }
            Document document = FileDocumentManager.getInstance().getDocument(file.virtualFile());
            if (document != null) {
                return document.getText();
            }
            return VfsUtilCore.loadText(file.virtualFile());
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String sourceLabel(AppConfigScanner.ConfigFile file, YamlDocument document) {
        if (document == null) {
            return file.fileName();
        }
        return file.fileName() + " doc " + document.index();
    }

    private static String profileLabel(AppConfigScanner.ConfigFile file, YamlDocument document) {
        if (document != null && document.profileExpression() != null) {
            return document.profileExpression();
        }
        return file.profileName() == null ? "base" : file.profileName();
    }

    private static boolean isSpringProfileActivationKey(String key) {
        return key.equals("spring.profiles.active")
            || key.equals("spring.profiles")
            || key.equals("spring.config.activate.on-profile");
    }

    private static boolean matchesAnyProfile(String expression, Set<String> activeProfiles) {
        for (String token : expression.split("[,|]")) {
            String normalized = token.trim();
            if (normalized.startsWith("!")) {
                continue;
            }
            if (activeProfiles.contains(normalized.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static List<YamlDocument> parseYamlDocuments(AppConfigScanner.ConfigFile file, String text) {
        List<YamlDocument> documents = new ArrayList<>();
        List<String> current = new ArrayList<>();
        int index = 1;
        int startLine = 1;
        String[] lines = text.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().equals("---")) {
                documents.add(parseYamlDocument(file, current, index++, startLine));
                current.clear();
                startLine = i + 2;
            } else {
                current.add(lines[i]);
            }
        }
        documents.add(parseYamlDocument(file, current, index, startLine));
        return documents;
    }

    private static YamlDocument parseYamlDocument(
        AppConfigScanner.ConfigFile file,
        List<String> lines,
        int index,
        int startLine
    ) {
        List<PathPart> stack = new ArrayList<>();
        List<ParsedValue> values = new ArrayList<>();
        Map<String, SequenceValue> sequenceValues = new LinkedHashMap<>();

        for (int i = 0; i < lines.size(); i++) {
            String originalLine = lines.get(i);
            String withoutComment = stripYamlComment(originalLine);
            if (withoutComment.trim().isEmpty()) {
                continue;
            }

            int indent = countLeadingSpaces(withoutComment);
            String trimmed = withoutComment.trim();
            if (trimmed.startsWith("-")) {
                collectSequenceValue(stack, sequenceValues, trimmed, startLine + i);
                continue;
            }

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
            } else {
                String key = fullKey(stack, keyPart);
                if (isBlockScalar(valuePart)) {
                    BlockScalar blockScalar = collectBlockScalar(lines, i + 1, indent, startLine + i);
                    values.add(new ParsedValue(key, valuePart + "\n" + blockScalar.value(), startLine + i));
                    i = blockScalar.endIndex();
                } else {
                    values.add(new ParsedValue(key, unquote(valuePart), startLine + i));
                }
            }
        }

        for (SequenceValue sequenceValue : sequenceValues.values()) {
            values.add(new ParsedValue(
                sequenceValue.key(),
                sequenceValue.items().stream()
                    .map(AppConfigValueResolver::formatSequenceItem)
                    .toList()
                    .toString(),
                sequenceValue.lineNumber()
            ));
        }

        String profileExpression = firstValue(values, "spring.config.activate.on-profile");
        if (profileExpression == null) {
            profileExpression = firstValue(values, "spring.profiles");
        }
        return new YamlDocument(file, index, profileExpression, values);
    }

    private static boolean isBlockScalar(String valuePart) {
        return valuePart.equals("|")
            || valuePart.equals(">")
            || valuePart.startsWith("|")
            || valuePart.startsWith(">");
    }

    private static BlockScalar collectBlockScalar(
        List<String> lines,
        int startIndex,
        int parentIndent,
        int fallbackLineNumber
    ) {
        List<String> blockLines = new ArrayList<>();
        int endIndex = startIndex - 1;
        int blockIndent = -1;

        for (int i = startIndex; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.trim().isEmpty()) {
                blockLines.add("");
                endIndex = i;
                continue;
            }

            int indent = countLeadingSpaces(line);
            if (indent <= parentIndent) {
                break;
            }
            if (blockIndent < 0) {
                blockIndent = indent;
            }

            int stripLength = Math.min(blockIndent, line.length());
            blockLines.add(line.substring(stripLength));
            endIndex = i;
        }

        return new BlockScalar(String.join("\n", blockLines), Math.max(endIndex, startIndex - 1), fallbackLineNumber);
    }

    private static void collectSequenceValue(
        List<PathPart> stack,
        Map<String, SequenceValue> sequenceValues,
        String trimmed,
        int lineNumber
    ) {
        if (stack.isEmpty()) {
            return;
        }
        String item = trimmed.substring(1).trim();
        if (item.isEmpty() || item.contains(":")) {
            return;
        }
        String key = fullKey(stack, null);
        SequenceValue sequenceValue = sequenceValues.computeIfAbsent(key, ignored -> new SequenceValue(key, lineNumber));
        sequenceValue.items().add(unquote(item));
    }

    private static String formatSequenceItem(String item) {
        return item;
    }

    private static List<ParsedValue> parseProperties(AppConfigScanner.ConfigFile file, String text) {
        List<ParsedValue> values = new ArrayList<>();
        String[] lines = text.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            int separatorIndex = separatorIndex(line);
            if (separatorIndex <= 0) {
                continue;
            }
            String key = line.substring(0, separatorIndex).trim();
            String value = line.substring(separatorIndex + 1).trim();
            values.add(new ParsedValue(key, value, i + 1));
        }
        return values;
    }

    private static int separatorIndex(String line) {
        int equalsIndex = line.indexOf('=');
        int colonIndex = line.indexOf(':');
        if (equalsIndex < 0) {
            return colonIndex;
        }
        if (colonIndex < 0) {
            return equalsIndex;
        }
        return Math.min(equalsIndex, colonIndex);
    }

    private static String firstValue(List<ParsedValue> values, String key) {
        return values.stream()
            .filter(value -> value.key().equals(key))
            .map(ParsedValue::value)
            .findFirst()
            .orElse(null);
    }

    private static String stripYamlComment(String line) {
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        for (int i = 0; i < line.length(); i++) {
            char character = line.charAt(i);
            if (character == '\'' && !inDoubleQuote) {
                inSingleQuote = !inSingleQuote;
            } else if (character == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
            } else if (character == '#' && !inSingleQuote && !inDoubleQuote) {
                return line.substring(0, i);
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
        if (leafKey != null) {
            parts.add(leafKey);
        }
        return String.join(".", parts);
    }

    private static String unquote(String value) {
        if (value.length() >= 2
            && ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private record PathPart(int indent, String key) {
    }

    private record ParsedValue(String key, String value, int lineNumber) {
    }

    private record SequenceValue(String key, int lineNumber, List<String> items) {
        private SequenceValue(String key, int lineNumber) {
            this(key, lineNumber, new ArrayList<>());
        }
    }

    private record BlockScalar(String value, int endIndex, int lineNumber) {
    }

    private record YamlDocument(
        AppConfigScanner.ConfigFile file,
        int index,
        String profileExpression,
        List<ParsedValue> values
    ) {
    }

    record ResolvedConfig(
        List<String> activeProfiles,
        List<EffectiveValue> effectiveValues,
        List<ValueCandidate> allValues
    ) {
    }

    record EffectiveValue(String key, ValueCandidate winner, List<ValueCandidate> overriddenValues) {
    }

    record ValueCandidate(
        String key,
        String value,
        String path,
        String source,
        String profile,
        int lineNumber,
        int order,
        boolean used
    ) {
        String location() {
            return path + ":" + lineNumber;
        }
    }
}
