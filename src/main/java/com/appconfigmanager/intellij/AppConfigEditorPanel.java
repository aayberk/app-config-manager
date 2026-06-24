package com.appconfigmanager.intellij;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;

import javax.swing.BorderFactory;
import javax.swing.AbstractAction;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

final class AppConfigEditorPanel {
    private static final TextAttributes OVERRIDDEN_ATTRIBUTES =
        backgroundAttributes(new JBColor(0xFFE0E0, 0x5A2D2D));
    private static final TextAttributes EFFECTIVE_ATTRIBUTES =
        backgroundAttributes(new JBColor(0xDDF6DD, 0x254D31));
    private static final TextAttributes SKIPPED_ATTRIBUTES =
        backgroundAttributes(new JBColor(0xFFF3CD, 0x4C4325));

    private final Project project;
    private final JPanel content = new JPanel(new BorderLayout(0, 8));
    private final JBLabel titleLabel = new JBLabel("Select a config file");
    private final JBLabel subtitleLabel = new JBLabel("Overrides will be highlighted in the editable raw file.");
    private final Document rawDocument = EditorFactory.getInstance().createDocument("");
    private final Editor rawEditor;
    private final JBLabel saveStatusLabel = new JBLabel(" ");
    private final Map<Integer, String> lineTooltips = new HashMap<>();
    private final List<RangeHighlighter> profileHighlightTags = new ArrayList<>();
    private final Runnable modifiedStateChanged;
    private final Timer autoSaveTimer;
    private MergedRender currentMergedRender;
    private boolean loadingEditorText;
    private boolean saving;
    private boolean modified;
    private boolean hasShownContent;
    private String displayKey;

    private AppConfigScanner.ModuleConfigFiles currentModule;
    private AppConfigScanner.ConfigFile currentFile;

    AppConfigEditorPanel(Project project, Runnable modifiedStateChanged) {
        this.project = project;
        this.modifiedStateChanged = modifiedStateChanged;
        this.autoSaveTimer = new Timer(1200, event -> saveCurrentFile());
        this.autoSaveTimer.setRepeats(false);
        this.rawEditor = EditorFactory.getInstance()
            .createEditor(rawDocument, project, fileTypeForExtension("yml"), false);
        this.rawDocument.addDocumentListener(new DocumentListener() {
            @Override
            public void documentChanged(@org.jetbrains.annotations.NotNull DocumentEvent event) {
                if (!loadingEditorText) {
                    markModified(true);
                    scheduleAutoSave();
                }
            }
        });
        content.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 1, 1, 1, new JBColor(0xDFE1E5, 0x3C3F41)),
            BorderFactory.createEmptyBorder(10, 10, 10, 10)
        ));
        content.add(createHeader(), BorderLayout.NORTH);
        content.add(createEditor(), BorderLayout.CENTER);
    }

    JComponent getContent() {
        return content;
    }

    JComponent getPreferredFocusedComponent() {
        return rawEditor.getContentComponent();
    }

    void dispose() {
        autoSaveTimer.stop();
        EditorFactory.getInstance().releaseEditor(rawEditor);
    }

    boolean isModified() {
        return modified;
    }

    boolean canReloadFromExternalChange() {
        return !modified && !saving && !loadingEditorText;
    }

    void showConfig(AppConfigScanner.ModuleConfigFiles module, AppConfigScanner.ConfigFile selectedFile) {
        currentModule = module;
        currentFile = selectedFile;
        prepareDisplayTarget("file:" + selectedFile.virtualFile().getPath());
        titleLabel.setText(selectedFile.fileName());
        subtitleLabel.setText("Resolving profile overrides for module " + module.moduleName() + "...");
        saveStatusLabel.setText(" ");
        lineTooltips.clear();
        clearProfileHighlights();
        configureEditorHighlighter(selectedFile.fileName());
        if (!hasShownContent) {
            setEditorText("");
        }

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            AppConfigValueResolver.ResolvedConfig resolvedConfig = ApplicationManager.getApplication()
                .runReadAction((com.intellij.openapi.util.Computable<AppConfigValueResolver.ResolvedConfig>) () ->
                    AppConfigValueResolver.resolve(module));
            String rawText = ApplicationManager.getApplication()
                .runReadAction((com.intellij.openapi.util.Computable<String>) () -> readText(selectedFile));

            SwingUtilities.invokeLater(() -> showResolvedConfig(module, selectedFile, resolvedConfig, rawText));
        });
    }

    void showMergedModule(AppConfigScanner.ModuleConfigFiles module) {
        currentModule = module;
        currentFile = null;
        prepareDisplayTarget("module:" + module.moduleName());
        titleLabel.setText(module.moduleName() + " merged config");
        subtitleLabel.setText("Resolving active profile values for module " + module.moduleName() + "...");
        saveStatusLabel.setText(" ");
        lineTooltips.clear();
        clearProfileHighlights();
        configureEditorHighlighter("application.yml");
        if (!hasShownContent) {
            setEditorText("");
        }

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            AppConfigValueResolver.ResolvedConfig resolvedConfig = ApplicationManager.getApplication()
                .runReadAction((com.intellij.openapi.util.Computable<AppConfigValueResolver.ResolvedConfig>) () ->
                    AppConfigValueResolver.resolve(module));

            SwingUtilities.invokeLater(() -> showMergedConfig(module, resolvedConfig));
        });
    }

    private JComponent createHeader() {
        JPanel header = new JPanel(new BorderLayout(8, 0));
        JPanel labels = new JPanel(new BorderLayout(0, 2));
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, titleLabel.getFont().getSize2D() + 3));
        subtitleLabel.setForeground(new JBColor(0x6B7280, 0xA8ADB5));
        labels.add(titleLabel, BorderLayout.NORTH);
        labels.add(subtitleLabel, BorderLayout.SOUTH);

        JPanel actions = new JPanel();
        actions.setLayout(new BoxLayout(actions, BoxLayout.X_AXIS));
        actions.add(saveStatusLabel);

        header.add(labels, BorderLayout.CENTER);
        header.add(actions, BorderLayout.EAST);
        return header;
    }

    private JComponent createEditor() {
        rawEditor.getSettings().setUseSoftWraps(false);
        rawEditor.getSettings().setLineNumbersShown(true);
        rawEditor.getSettings().setFoldingOutlineShown(true);
        bindSaveShortcut(rawEditor.getContentComponent());
        rawEditor.getContentComponent().addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseMoved(MouseEvent event) {
                int line = lineAt(event);
                rawEditor.getContentComponent().setToolTipText(lineTooltips.get(line));
            }
        });
        return rawEditor.getComponent();
    }

    private void bindSaveShortcut(JComponent editorComponent) {
        editorComponent.getInputMap(JComponent.WHEN_FOCUSED)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.META_DOWN_MASK), "appConfigSave");
        editorComponent.getInputMap(JComponent.WHEN_FOCUSED)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK), "appConfigSave");
        editorComponent.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.META_DOWN_MASK), "appConfigSave");
        editorComponent.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.CTRL_DOWN_MASK), "appConfigSave");
        editorComponent.getActionMap().put("appConfigSave", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                saveCurrentFile();
            }
        });
    }

    private void showResolvedConfig(
        AppConfigScanner.ModuleConfigFiles module,
        AppConfigScanner.ConfigFile selectedFile,
        AppConfigValueResolver.ResolvedConfig resolvedConfig,
        String rawText
    ) {
        String activeProfiles = resolvedConfig.activeProfiles().isEmpty()
            ? "none"
            : String.join(", ", resolvedConfig.activeProfiles());
        titleLabel.setText(selectedFile.fileName());
        subtitleLabel.setText(module.moduleName() + " / active profiles: " + activeProfiles);
        currentMergedRender = null;
        configureEditorHighlighter(selectedFile.fileName());
        replaceEditorTextForDisplay(rawText);
        if (!selectedFile.isLocalConfigFile()) {
            applyProfileHighlights(selectedFile, resolvedConfig);
        }
    }

    private void showMergedConfig(
        AppConfigScanner.ModuleConfigFiles module,
        AppConfigValueResolver.ResolvedConfig resolvedConfig
    ) {
        String activeProfiles = resolvedConfig.activeProfiles().isEmpty()
            ? "none"
            : String.join(", ", resolvedConfig.activeProfiles());
        titleLabel.setText(module.moduleName() + " merged config");
        subtitleLabel.setText(module.moduleName() + " / active profiles: " + activeProfiles);
        configureEditorHighlighter("application.yml");
        boolean includeOverriddenValues = !usesLocalConfig(module);
        MergedRender mergedRender = mergedYamlText(resolvedConfig, includeOverriddenValues);
        currentMergedRender = mergedRender;
        replaceEditorTextForDisplay(mergedRender.text());
        clearProfileHighlights();
        if (includeOverriddenValues) {
            applyMergedHighlights(mergedRender);
        }
    }

    private MergedRender mergedYamlText(
        AppConfigValueResolver.ResolvedConfig resolvedConfig,
        boolean includeOverriddenValues
    ) {
        StringBuilder output = new StringBuilder();
        Map<Integer, String> tooltipsByLine = new HashMap<>();
        Map<Integer, MergedLineBinding> bindingsByLine = new HashMap<>();
        List<Integer> overriddenLines = new ArrayList<>();
        List<Integer> effectiveProfileLines = new ArrayList<>();

        MergedNode root = new MergedNode();
        for (AppConfigValueResolver.EffectiveValue effectiveValue : resolvedConfig.effectiveValues()) {
            addMergedValue(root, effectiveValue);
        }
        appendMergedNode(
            output,
            root,
            0,
            new LineCounter(),
            tooltipsByLine,
            bindingsByLine,
            overriddenLines,
            effectiveProfileLines,
            includeOverriddenValues
        );
        return new MergedRender(output.toString(), tooltipsByLine, bindingsByLine, overriddenLines, effectiveProfileLines);
    }

    private void addMergedValue(MergedNode root, AppConfigValueResolver.EffectiveValue effectiveValue) {
        String[] parts = effectiveValue.key().split("\\.");
        MergedNode node = root;
        for (String part : parts) {
            node = node.children.computeIfAbsent(part, ignored -> new MergedNode());
        }
        node.value = effectiveValue.winner().value();
        node.source = effectiveValue.winner().location();
        node.profile = effectiveValue.winner().profile();
        node.winner = effectiveValue.winner();
        node.overrides = effectiveValue.overriddenValues();
    }

    private void appendMergedNode(
        StringBuilder output,
        MergedNode node,
        int indent,
        LineCounter lineCounter,
        Map<Integer, String> tooltipsByLine,
        Map<Integer, MergedLineBinding> bindingsByLine,
        List<Integer> overriddenLines,
        List<Integer> effectiveProfileLines,
        boolean includeOverriddenValues
    ) {
        List<Map.Entry<String, MergedNode>> entries = new ArrayList<>(node.children.entrySet());
        entries.sort(Comparator.comparing(Map.Entry::getKey, String.CASE_INSENSITIVE_ORDER));

        for (Map.Entry<String, MergedNode> entry : entries) {
            String key = entry.getKey();
            MergedNode child = entry.getValue();
            String padding = " ".repeat(indent);
            if (child.value == null) {
                output.append(padding).append(key).append(":\n");
                lineCounter.increment();
                appendMergedNode(
                    output,
                    child,
                    indent + 2,
                    lineCounter,
                    tooltipsByLine,
                    bindingsByLine,
                    overriddenLines,
                    effectiveProfileLines,
                    includeOverriddenValues
                );
            } else {
                List<AppConfigValueResolver.ValueCandidate> visibleOverrides = includeOverriddenValues
                    ? child.overrides
                    : List.of();
                for (AppConfigValueResolver.ValueCandidate overriddenValue : visibleOverrides) {
                    output.append(padding)
                        .append(key)
                        .append(": ")
                        .append(formatYamlValue(overriddenValue.value()))
                        .append("\n");
                    int overriddenLine = lineCounter.increment();
                    overriddenLines.add(overriddenLine);
                    bindingsByLine.put(overriddenLine, new MergedLineBinding(overriddenValue, 0));
                    tooltipsByLine.put(overriddenLine, "Overridden: " + overriddenValue.location()
                        + " = " + overriddenValue.value());
                }

                String renderedEntry = formatYamlEntry(key, child.value, indent);
                output.append(padding).append(renderedEntry);
                List<Integer> renderedLines = new ArrayList<>();
                int lineNumber = lineCounter.increment();
                renderedLines.add(lineNumber);
                for (int extraLine = 1; extraLine < renderedLineCount(renderedEntry); extraLine++) {
                    renderedLines.add(lineCounter.increment());
                }
                if (isProfileValue(child)) {
                    effectiveProfileLines.addAll(renderedLines);
                }
                putBindings(bindingsByLine, renderedLines, child.winner);
                if (!child.overrides.isEmpty()) {
                    putTooltips(tooltipsByLine, renderedLines, child.source + " overrides " + overriddenText(child.overrides));
                } else if (child.source != null) {
                    putTooltips(tooltipsByLine, renderedLines, "Source: " + child.source);
                }
            }
        }
    }

    private void putTooltips(Map<Integer, String> tooltipsByLine, List<Integer> lines, String tooltip) {
        for (Integer line : lines) {
            tooltipsByLine.put(line, tooltip);
        }
    }

    private void putBindings(
        Map<Integer, MergedLineBinding> bindingsByLine,
        List<Integer> lines,
        AppConfigValueResolver.ValueCandidate value
    ) {
        for (int index = 0; index < lines.size(); index++) {
            bindingsByLine.put(lines.get(index), new MergedLineBinding(value, index));
        }
    }

    private boolean isProfileValue(MergedNode child) {
        return child.profile != null && !"base".equalsIgnoreCase(child.profile);
    }

    private void applyMergedHighlights(MergedRender mergedRender) {
        lineTooltips.clear();
        lineTooltips.putAll(mergedRender.tooltipsByLine());
        for (Integer lineNumber : mergedRender.overriddenLines()) {
            highlightLine(lineNumber, OVERRIDDEN_ATTRIBUTES);
        }
        for (Integer lineNumber : mergedRender.effectiveProfileLines()) {
            highlightLine(lineNumber, EFFECTIVE_ATTRIBUTES);
        }
    }

    private boolean usesLocalConfig(AppConfigScanner.ModuleConfigFiles module) {
        return AppConfigLocalConfigService.localConfigFile(module) != null;
    }

    private String formatYamlValue(String value) {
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

    private String formatYamlEntry(String key, String value, int indent) {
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

    private boolean isBlockScalar(String value) {
        return value.startsWith("|\n")
            || value.startsWith(">\n")
            || (value.length() > 1 && (value.charAt(0) == '|' || value.charAt(0) == '>') && value.charAt(1) != ' ');
    }

    private String formatBlockScalarEntry(String key, String value, int indent) {
        String[] parts = value.split("\\R", -1);
        String marker = parts.length == 0 || parts[0].isBlank() ? "|" : parts[0].trim();
        String padding = " ".repeat(indent + 2);
        StringBuilder output = new StringBuilder(key).append(": ").append(marker).append("\n");
        for (int index = 1; index < parts.length; index++) {
            output.append(padding).append(parts[index]).append("\n");
        }
        return output.toString();
    }

    private boolean isInlineList(String value) {
        return value.startsWith("[") && value.endsWith("]");
    }

    private List<String> inlineListItems(String value) {
        String body = value.substring(1, value.length() - 1).trim();
        if (body.isEmpty()) {
            return List.of();
        }
        return List.of(body.split("\\s*,\\s*"));
    }

    private int renderedLineCount(String value) {
        return Math.max(1, value.split("\\R", -1).length - 1);
    }

    private void applyProfileHighlights(
        AppConfigScanner.ConfigFile selectedFile,
        AppConfigValueResolver.ResolvedConfig resolvedConfig
    ) {
        Map<Integer, AppConfigValueResolver.ValueCandidate> overridingValuesByOrder = new HashMap<>();
        Map<Integer, AppConfigValueResolver.EffectiveValue> effectiveValuesByWinnerOrder = new HashMap<>();

        for (AppConfigValueResolver.EffectiveValue effectiveValue : resolvedConfig.effectiveValues()) {
            effectiveValuesByWinnerOrder.put(effectiveValue.winner().order(), effectiveValue);
            for (AppConfigValueResolver.ValueCandidate overriddenValue : effectiveValue.overriddenValues()) {
                overridingValuesByOrder.put(overriddenValue.order(), effectiveValue.winner());
            }
        }

        lineTooltips.clear();
        clearProfileHighlights();
        for (AppConfigValueResolver.ValueCandidate value : resolvedConfig.allValues()) {
            if (!value.path().equals(selectedFile.relativePath())) {
                continue;
            }

            AppConfigValueResolver.ValueCandidate overridingValue = overridingValuesByOrder.get(value.order());
            if (overridingValue != null) {
                highlightLine(value.lineNumber(), OVERRIDDEN_ATTRIBUTES);
                lineTooltips.put(value.lineNumber(), "Overridden by " + overridingValue.location()
                    + " = " + overridingValue.value());
                continue;
            }

            AppConfigValueResolver.EffectiveValue effectiveValue = effectiveValuesByWinnerOrder.get(value.order());
            if (effectiveValue != null && !effectiveValue.overriddenValues().isEmpty()) {
                highlightLine(value.lineNumber(), EFFECTIVE_ATTRIBUTES);
                lineTooltips.put(value.lineNumber(), "Overrides "
                    + overriddenText(effectiveValue.overriddenValues()));
                continue;
            }

            if (!value.used()) {
                highlightLine(value.lineNumber(), SKIPPED_ATTRIBUTES);
                lineTooltips.put(value.lineNumber(), "Skipped because profile is inactive: " + value.profile());
            }
        }
    }

    private void highlightLine(int lineNumber, TextAttributes attributes) {
        int zeroBasedLine = lineNumber - 1;
        if (zeroBasedLine < 0 || zeroBasedLine >= rawDocument.getLineCount()) {
            return;
        }
        int startOffset = rawDocument.getLineStartOffset(zeroBasedLine);
        int endOffset = rawDocument.getLineEndOffset(zeroBasedLine);
        RangeHighlighter highlighter = rawEditor.getMarkupModel().addRangeHighlighter(
            startOffset,
            endOffset,
            HighlighterLayer.SELECTION - 1,
            attributes,
            HighlighterTargetArea.EXACT_RANGE
        );
        profileHighlightTags.add(highlighter);
    }

    private void clearProfileHighlights() {
        for (RangeHighlighter highlighter : profileHighlightTags) {
            rawEditor.getMarkupModel().removeHighlighter(highlighter);
        }
        profileHighlightTags.clear();
    }

    private int lineAt(MouseEvent event) {
        return rawEditor.xyToLogicalPosition(event.getPoint()).line + 1;
    }

    private void setEditorText(String text) {
        autoSaveTimer.stop();
        loadingEditorText = true;
        try {
            WriteCommandAction.runWriteCommandAction(project, () -> rawDocument.setText(text));
            markModified(false);
        } finally {
            loadingEditorText = false;
        }
    }

    private void setEditorTextPreservingCaret(String text) {
        int offset = rawEditor.getCaretModel().getOffset();
        Rectangle visibleArea = rawEditor.getScrollingModel().getVisibleArea();
        setEditorText(text);
        rawEditor.getCaretModel().moveToOffset(Math.min(offset, rawDocument.getTextLength()));
        rawEditor.getScrollingModel().scrollHorizontally(visibleArea.x);
        rawEditor.getScrollingModel().scrollVertically(visibleArea.y);
    }

    private void replaceEditorTextForDisplay(String text) {
        if (hasShownContent) {
            setEditorTextPreservingCaret(text);
        } else {
            setEditorText(text);
            moveCaretToTop();
            hasShownContent = true;
        }
    }

    private void prepareDisplayTarget(String newDisplayKey) {
        if (!newDisplayKey.equals(displayKey)) {
            displayKey = newDisplayKey;
            hasShownContent = false;
        }
    }

    private String getEditorText() {
        return rawDocument.getText();
    }

    private void moveCaretToTop() {
        rawEditor.getCaretModel().moveToOffset(0);
        rawEditor.getScrollingModel().scrollToCaret(ScrollType.MAKE_VISIBLE);
    }

    private void configureEditorHighlighter(String fileName) {
        ((EditorEx) rawEditor).setHighlighter(EditorHighlighterFactory.getInstance()
            .createEditorHighlighter(project, fileTypeForExtension(extension(fileName))));
    }

    private FileType fileTypeForExtension(String extension) {
        String resolvedExtension = extension == null || extension.isBlank() ? "yml" : extension;
        return FileTypeManager.getInstance().getFileTypeByExtension(resolvedExtension);
    }

    private String extension(String fileName) {
        int index = fileName.lastIndexOf('.');
        return index < 0 || index == fileName.length() - 1 ? "yml" : fileName.substring(index + 1);
    }

    private static TextAttributes backgroundAttributes(java.awt.Color color) {
        TextAttributes attributes = new TextAttributes();
        attributes.setBackgroundColor(color);
        return attributes;
    }

    private void markModified(boolean value) {
        if (modified == value) {
            return;
        }
        modified = value;
        saveStatusLabel.setText(value ? "Modified" : " ");
        modifiedStateChanged.run();
    }

    private void scheduleAutoSave() {
        if (saving) {
            return;
        }
        autoSaveTimer.restart();
    }

    private void runWriteSafeSave(Runnable saveAction) {
        ApplicationManager.getApplication().invokeLater(
            () -> WriteCommandAction.runWriteCommandAction(project, saveAction),
            ModalityState.defaultModalityState()
        );
    }

    private void writeConfigFileText(AppConfigScanner.ConfigFile file, String text) {
        Document document = FileDocumentManager.getInstance().getDocument(file.virtualFile());
        if (document == null) {
            throw new IllegalStateException("Document not available for " + file.relativePath());
        }
        if (!document.getText().equals(text)) {
            document.setText(text);
        }
        FileDocumentManager.getInstance().saveDocument(document);
    }

    private String overriddenText(List<AppConfigValueResolver.ValueCandidate> overriddenValues) {
        return overriddenValues.stream()
            .map(value -> value.location() + " = " + value.value())
            .collect(Collectors.joining(", "));
    }

    private void saveCurrentFile() {
        if (!modified || saving || loadingEditorText) {
            return;
        }
        if (currentFile == null && currentModule != null) {
            saveMergedModule();
            return;
        }
        if (currentFile == null) {
            return;
        }

        String text = getEditorText();
        saving = true;
        saveStatusLabel.setText("Saving...");
        runWriteSafeSave(() -> {
            try {
                writeConfigFileText(currentFile, text);
                if (getEditorText().equals(text)) {
                    markModified(false);
                    saveStatusLabel.setText("Saved");
                } else {
                    markModified(true);
                    scheduleAutoSave();
                }
            } catch (Exception exception) {
                saveStatusLabel.setText("Save failed: " + exception.getMessage());
            } finally {
                saving = false;
            }
        });
    }

    private void saveMergedModule() {
        if (currentMergedRender == null || currentModule == null) {
            return;
        }

        saving = true;
        saveStatusLabel.setText("Saving...");
        runWriteSafeSave(() -> {
            try {
                AppConfigScanner.ConfigFile localConfigFile = AppConfigLocalConfigService.localConfigFile(currentModule);
                if (localConfigFile != null) {
                    saveMergedModuleToLocalFile(localConfigFile);
                    return;
                }

                String[] originalLines = splitLines(currentMergedRender.text());
                String[] editedLines = splitLines(getEditorText());
                List<MergedEdit> mergedEdits = mergedEdits(originalLines, editedLines);
                if (mergedEdits.isEmpty()) {
                    markModified(false);
                    saveStatusLabel.setText("No changes");
                    return;
                }

                Map<AppConfigScanner.ConfigFile, List<MergedEdit>> editsByFile = groupEditsByFile(mergedEdits);
                for (Map.Entry<AppConfigScanner.ConfigFile, List<MergedEdit>> entry : editsByFile.entrySet()) {
                    String updatedText = applyEdits(readText(entry.getKey()), entry.getValue());
                    writeConfigFileText(entry.getKey(), updatedText);
                }
                AppConfigScanner.ModuleConfigFiles refreshedModule = refreshedCurrentModule();
                if (refreshedModule != null) {
                    currentModule = refreshedModule;
                    AppConfigValueResolver.ResolvedConfig resolvedConfig = AppConfigValueResolver.resolve(refreshedModule);
                    currentMergedRender = mergedYamlText(resolvedConfig, !usesLocalConfig(refreshedModule));
                    if (getEditorText().equals(String.join("\n", editedLines))
                        && !currentMergedRender.text().equals(getEditorText())) {
                        setEditorTextPreservingCaret(currentMergedRender.text());
                    }
                    clearProfileHighlights();
                    if (!usesLocalConfig(refreshedModule)) {
                        applyMergedHighlights(currentMergedRender);
                    }
                }
                if (getEditorText().equals(currentMergedRender.text())) {
                    markModified(false);
                    saveStatusLabel.setText("Saved");
                } else {
                    markModified(true);
                    scheduleAutoSave();
                }
            } catch (Exception exception) {
                saveStatusLabel.setText("Save failed: " + exception.getMessage());
            } finally {
                saving = false;
            }
        });
    }

    private void saveMergedModuleToLocalFile(AppConfigScanner.ConfigFile localConfigFile) {
        String editedText = getEditorText();
        Map<String, String> editedValues = AppConfigValueResolver.parseYamlValues(editedText);
        Map<String, String> baseValues = effectiveValues(withoutLocalConfig(currentModule));
        Map<String, String> localOverrides = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : editedValues.entrySet()) {
            if (!Objects.equals(entry.getValue(), baseValues.get(entry.getKey()))) {
                localOverrides.put(entry.getKey(), entry.getValue());
            }
        }
        writeConfigFileText(localConfigFile, AppConfigLocalConfigService.renderLocalYaml(localOverrides));

        AppConfigScanner.ModuleConfigFiles refreshedModule = refreshedCurrentModule();
        if (refreshedModule != null) {
            currentModule = refreshedModule;
            AppConfigValueResolver.ResolvedConfig resolvedConfig = AppConfigValueResolver.resolve(refreshedModule);
            currentMergedRender = mergedYamlText(resolvedConfig, !usesLocalConfig(refreshedModule));
            if (getEditorText().equals(editedText) && !currentMergedRender.text().equals(getEditorText())) {
                setEditorTextPreservingCaret(currentMergedRender.text());
            }
            clearProfileHighlights();
            if (!usesLocalConfig(refreshedModule)) {
                applyMergedHighlights(currentMergedRender);
            }
        }
        if (currentMergedRender != null && getEditorText().equals(currentMergedRender.text())) {
            markModified(false);
            saveStatusLabel.setText("Saved to local");
        } else {
            markModified(true);
            scheduleAutoSave();
        }
    }

    private Map<String, String> effectiveValues(AppConfigScanner.ModuleConfigFiles module) {
        Map<String, String> valuesByKey = new LinkedHashMap<>();
        for (AppConfigValueResolver.EffectiveValue effectiveValue : AppConfigValueResolver.resolve(module).effectiveValues()) {
            valuesByKey.put(effectiveValue.key(), effectiveValue.winner().value());
        }
        return valuesByKey;
    }

    private AppConfigScanner.ModuleConfigFiles withoutLocalConfig(AppConfigScanner.ModuleConfigFiles module) {
        return new AppConfigScanner.ModuleConfigFiles(
            module.moduleName(),
            module.files().stream()
                .filter(file -> !file.isLocalConfigFile())
                .toList()
        );
    }

    private AppConfigScanner.ModuleConfigFiles refreshedCurrentModule() {
        if (currentModule == null || project == null) {
            return currentModule;
        }
        return AppConfigScanner.scan(project).stream()
            .filter(module -> module.moduleName().equals(currentModule.moduleName()))
            .findFirst()
            .orElse(currentModule);
    }

    private List<MergedEdit> mergedEdits(String[] originalLines, String[] editedLines) {
        List<MergedEdit> edits = new ArrayList<>();
        int originalIndex = 0;
        int editedIndex = 0;

        while (originalIndex < originalLines.length || editedIndex < editedLines.length) {
            if (originalIndex < originalLines.length
                && editedIndex < editedLines.length
                && originalLines[originalIndex].equals(editedLines[editedIndex])) {
                originalIndex++;
                editedIndex++;
                continue;
            }

            if (originalIndex < originalLines.length
                && editedIndex < editedLines.length
                && nextLinesMatch(originalLines, editedLines, originalIndex, editedIndex)) {
                MergedLineBinding binding = bindingAt(originalIndex);
                if (binding == null) {
                    if (isIgnorableGeneratedLineChange(originalLines[originalIndex], editedLines[editedIndex])) {
                        originalIndex++;
                        editedIndex++;
                        continue;
                    }
                    throw unmappedLineException("Changed", originalIndex, originalLines[originalIndex]);
                }
                edits.add(new MergedEdit(binding, EditType.REPLACE, valueFromEditedMergedLine(editedLines[editedIndex])));
                originalIndex++;
                editedIndex++;
                continue;
            }

            if (editedIndex + 1 < editedLines.length
                && originalIndex < originalLines.length
                && originalLines[originalIndex].equals(editedLines[editedIndex + 1])) {
                MergedInsertionAnchor anchor = insertionAnchor(originalIndex);
                edits.add(new MergedEdit(anchor.binding(), anchor.type(), editedLines[editedIndex]));
                editedIndex++;
                continue;
            }

            if (originalIndex + 1 < originalLines.length
                && editedIndex < editedLines.length
                && originalLines[originalIndex + 1].equals(editedLines[editedIndex])) {
                MergedLineBinding binding = bindingAt(originalIndex);
                if (binding == null) {
                    throw unmappedLineException("Deleted", originalIndex, originalLines[originalIndex]);
                }
                edits.add(new MergedEdit(binding, EditType.DELETE, ""));
                originalIndex++;
                continue;
            }

            if (originalIndex < originalLines.length && editedIndex < editedLines.length) {
                MergedLineBinding binding = bindingAt(originalIndex);
                if (binding == null) {
                    if (isIgnorableGeneratedLineChange(originalLines[originalIndex], editedLines[editedIndex])) {
                        originalIndex++;
                        editedIndex++;
                        continue;
                    }
                    throw unmappedLineException("Changed", originalIndex, originalLines[originalIndex]);
                }
                edits.add(new MergedEdit(binding, EditType.REPLACE, valueFromEditedMergedLine(editedLines[editedIndex])));
                originalIndex++;
                editedIndex++;
            } else if (originalIndex < originalLines.length) {
                MergedLineBinding binding = bindingAt(originalIndex);
                if (binding == null) {
                    throw unmappedLineException("Deleted", originalIndex, originalLines[originalIndex]);
                }
                edits.add(new MergedEdit(binding, EditType.DELETE, ""));
                originalIndex++;
            } else {
                MergedInsertionAnchor anchor = insertionAnchor(originalIndex);
                edits.add(new MergedEdit(anchor.binding(), anchor.type(), editedLines[editedIndex]));
                editedIndex++;
            }
        }

        return edits;
    }

    private boolean nextLinesMatch(String[] originalLines, String[] editedLines, int originalIndex, int editedIndex) {
        return (originalIndex + 1 >= originalLines.length || editedIndex + 1 >= editedLines.length)
            || originalLines[originalIndex + 1].equals(editedLines[editedIndex + 1]);
    }

    private boolean isIgnorableGeneratedLineChange(String originalLine, String editedLine) {
        return isYamlContainerLine(originalLine)
            && isYamlContainerLine(editedLine)
            && originalLine.trim().equals(editedLine.trim());
    }

    private boolean isYamlContainerLine(String line) {
        String trimmed = line.trim();
        return trimmed.endsWith(":")
            && !trimmed.startsWith("-")
            && trimmed.indexOf(':') == trimmed.length() - 1;
    }

    private IllegalStateException unmappedLineException(String action, int zeroBasedMergedLine, String line) {
        return new IllegalStateException(action + " merged line " + (zeroBasedMergedLine + 1)
            + " is a generated YAML parent line and is not mapped to a single source file: " + line.trim());
    }

    private MergedLineBinding bindingAt(int zeroBasedMergedLine) {
        return currentMergedRender.bindingsByLine().get(zeroBasedMergedLine + 1);
    }

    private MergedInsertionAnchor insertionAnchor(int originalIndex) {
        for (int index = originalIndex - 1; index >= 0; index--) {
            MergedLineBinding binding = bindingAt(index);
            if (binding != null) {
                return new MergedInsertionAnchor(binding, EditType.INSERT_AFTER);
            }
        }
        for (int index = originalIndex; index < splitLines(currentMergedRender.text()).length; index++) {
            MergedLineBinding binding = bindingAt(index);
            if (binding != null) {
                return new MergedInsertionAnchor(binding, EditType.INSERT_BEFORE);
            }
        }
        throw new IllegalStateException("Inserted line is not near a mapped source line.");
    }

    private Map<AppConfigScanner.ConfigFile, List<MergedEdit>> groupEditsByFile(
        List<MergedEdit> editedValues
    ) {
        Map<AppConfigScanner.ConfigFile, List<MergedEdit>> editsByFile = new LinkedHashMap<>();
        for (MergedEdit edit : editedValues) {
            AppConfigScanner.ConfigFile configFile = configFileFor(edit.binding().value());
            if (configFile == null) {
                throw new IllegalStateException("Source file not found for " + edit.binding().value().location());
            }
            editsByFile
                .computeIfAbsent(configFile, ignored -> new ArrayList<>())
                .add(edit);
        }
        return editsByFile;
    }

    private AppConfigScanner.ConfigFile configFileFor(AppConfigValueResolver.ValueCandidate value) {
        return currentModule.files().stream()
            .filter(file -> file.relativePath().equals(value.path()))
            .findFirst()
            .orElse(null);
    }

    private String applyEdits(String text, List<MergedEdit> edits) {
        String[] lines = splitLines(text);
        List<MergedEdit> orderedEdits = edits.stream()
            .sorted(Comparator.comparingInt((MergedEdit edit) -> sourceLineIndex(edit.binding())).reversed())
            .toList();

        List<String> mutableLines = new ArrayList<>(List.of(lines));
        Set<Integer> editedLines = new HashSet<>();
        for (MergedEdit edit : orderedEdits) {
            int lineIndex = sourceLineIndex(edit.binding());
            if (edit.type() == EditType.INSERT_AFTER) {
                mutableLines.add(Math.min(lineIndex + 1, mutableLines.size()), edit.newValue());
            } else if (edit.type() == EditType.INSERT_BEFORE) {
                mutableLines.add(Math.max(0, lineIndex), edit.newValue());
            } else if (lineIndex >= 0 && lineIndex < mutableLines.size() && editedLines.add(lineIndex)) {
                if (edit.type() == EditType.DELETE) {
                    mutableLines.remove(lineIndex);
                } else {
                    mutableLines.set(lineIndex, replaceSourceLine(mutableLines.get(lineIndex), edit));
                }
            }
        }
        return String.join("\n", mutableLines);
    }

    private String replaceSourceLine(String originalLine, MergedEdit edit) {
        MergedLineBinding binding = edit.binding();
        if (isInlineList(binding.value().value()) && binding.relativeLineIndex() == 0) {
            return originalLine;
        }
        if (isBlockScalar(binding.value().value()) && binding.relativeLineIndex() > 0) {
            return leadingWhitespace(originalLine) + edit.newValue();
        }
        return replaceLineValue(originalLine, edit.newValue());
    }

    private int sourceLineIndex(MergedLineBinding binding) {
        if (isInlineList(binding.value().value())) {
            return binding.value().lineNumber() - 1 + Math.max(0, binding.relativeLineIndex() - 1);
        }
        if (isBlockScalar(binding.value().value())) {
            return binding.value().lineNumber() - 1 + binding.relativeLineIndex();
        }
        return binding.value().lineNumber() - 1;
    }

    private String replaceLineValue(String originalLine, String newValue) {
        String trimmed = originalLine.trim();
        if (trimmed.endsWith(": |") || trimmed.endsWith(": >") || trimmed.endsWith(": |-") || trimmed.endsWith(": >-")
            || trimmed.endsWith(": |+") || trimmed.endsWith(": >+")) {
            return newValue.isBlank() ? originalLine : replaceScalarLine(originalLine, newValue);
        }
        return replaceScalarLine(originalLine, newValue);
    }

    private String replaceScalarLine(String originalLine, String newValue) {
        String trimmed = originalLine.trim();
        if (trimmed.startsWith("-")) {
            int dashIndex = originalLine.indexOf('-');
            return originalLine.substring(0, dashIndex + 1) + " " + newValue.trim();
        }

        int separatorIndex = keyValueSeparatorIndex(originalLine);
        if (separatorIndex < 0) {
            return originalLine;
        }
        int valueStartIndex = separatorIndex + 1;
        while (valueStartIndex < originalLine.length()
            && Character.isWhitespace(originalLine.charAt(valueStartIndex))) {
            valueStartIndex++;
        }
        String spacing = originalLine.substring(separatorIndex + 1, valueStartIndex);
        if (spacing.isEmpty() && originalLine.charAt(separatorIndex) == ':') {
            spacing = " ";
        }
        return originalLine.substring(0, separatorIndex + 1) + spacing + newValue.trim();
    }

    private int keyValueSeparatorIndex(String line) {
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

    private String valueFromEditedMergedLine(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("-")) {
            return trimmed.substring(1).trim();
        }
        int colonIndex = line.indexOf(':');
        if (colonIndex < 0) {
            return trimmed;
        }
        return line.substring(colonIndex + 1).trim();
    }

    private String leadingWhitespace(String value) {
        int index = 0;
        while (index < value.length() && Character.isWhitespace(value.charAt(index))) {
            index++;
        }
        return value.substring(0, index);
    }

    private String[] splitLines(String text) {
        return text.split("\\R", -1);
    }

    private String readText(AppConfigScanner.ConfigFile file) {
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

    private static final class MergedNode {
        private final Map<String, MergedNode> children = new LinkedHashMap<>();
        private String value;
        private String source;
        private String profile;
        private AppConfigValueResolver.ValueCandidate winner;
        private List<AppConfigValueResolver.ValueCandidate> overrides = List.of();
    }

    private record MergedRender(
        String text,
        Map<Integer, String> tooltipsByLine,
        Map<Integer, MergedLineBinding> bindingsByLine,
        List<Integer> overriddenLines,
        List<Integer> effectiveProfileLines
    ) {
    }

    private record MergedLineBinding(AppConfigValueResolver.ValueCandidate value, int relativeLineIndex) {
    }

    private record MergedInsertionAnchor(MergedLineBinding binding, EditType type) {
    }

    private record MergedEdit(MergedLineBinding binding, EditType type, String newValue) {
    }

    private enum EditType {
        REPLACE,
        DELETE,
        INSERT_BEFORE,
        INSERT_AFTER
    }

    private static final class LineCounter {
        private int line;

        int increment() {
            line++;
            return line;
        }
    }
}
