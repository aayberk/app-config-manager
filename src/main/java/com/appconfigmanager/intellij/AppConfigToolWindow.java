package com.appconfigmanager.intellij;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.treeStructure.Tree;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.JToggleButton;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class AppConfigToolWindow {
    private static final String TREE_VIEW = "tree";
    private static final String EMPTY_VIEW = "empty";
    private static final Pattern CONFIG_FILE_PATTERN = Pattern.compile(
        "^application(?:-[A-Za-z0-9_.]+)?\\.(?:ya?ml|properties)$",
        Pattern.CASE_INSENSITIVE
    );

    private final Project project;
    private final JPanel content = new JPanel(new BorderLayout(0, 8));
    private final DefaultMutableTreeNode rootNode = new DefaultMutableTreeNode("Application Configs by Module");
    private final DefaultTreeModel treeModel = new DefaultTreeModel(rootNode);
    private final Tree tree = new Tree(treeModel);
    private final CardLayout centerLayout = new CardLayout();
    private final JPanel centerPanel = new JPanel(centerLayout);
    private final JBLabel summaryLabel = new JBLabel("0 modules / 0 files");
    private final JBLabel statusLabel = new JBLabel("Ready");
    private final LocalConfigToggle localConfigToggle = new LocalConfigToggle();
    private final Timer autoRefreshTimer = new Timer(300, event -> refresh());
    private boolean updatingLocalConfigToggle;

    AppConfigToolWindow(Project project) {
        this.project = project;
        autoRefreshTimer.setRepeats(false);
        content.add(createToolbar(), BorderLayout.NORTH);
        content.add(centerPanel, BorderLayout.CENTER);
        content.add(statusLabel, BorderLayout.SOUTH);
        content.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setRowHeight(0);
        tree.setCellRenderer(new ConfigTreeCellRenderer());
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 1) {
                    openConfigFileAt(event);
                }
            }
        });
        tree.addTreeSelectionListener(event -> updateLocalConfigToggle());

        centerPanel.add(new JBScrollPane(tree), TREE_VIEW);
        centerPanel.add(createEmptyPanel(), EMPTY_VIEW);

        setupAutoRefresh();
        refresh();
    }

    JComponent getContent() {
        return content;
    }

    private JComponent createToolbar() {
        JPanel toolbar = new JPanel();
        toolbar.setLayout(new BoxLayout(toolbar, BoxLayout.Y_AXIS));
        toolbar.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, new JBColor(0xDFE1E5, 0x3C3F41)),
            BorderFactory.createEmptyBorder(0, 0, 8, 0)
        ));

        JPanel actionsPanel = new JPanel();
        actionsPanel.setLayout(new BoxLayout(actionsPanel, BoxLayout.Y_AXIS));
        actionsPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        summaryLabel.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
        summaryLabel.setForeground(new JBColor(0x6B7280, 0xA8ADB5));
        summaryLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        localConfigToggle.setToolTipText("Enable or disable external local config for the selected module");
        localConfigToggle.addActionListener(event -> toggleLocalConfigForSelection());
        localConfigToggle.setAlignmentX(Component.LEFT_ALIGNMENT);
        updateLocalConfigToggle();
        actionsPanel.add(localConfigToggle);

        toolbar.add(summaryLabel);
        toolbar.add(javax.swing.Box.createVerticalStrut(6));
        toolbar.add(actionsPanel);
        return toolbar;
    }

    private void setupAutoRefresh() {
        project.getMessageBus().connect(project).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
            @Override
            public void after(List<? extends VFileEvent> events) {
                if (events.stream().anyMatch(AppConfigToolWindow::isRelevantConfigChange)) {
                    scheduleAutoRefresh();
                }
            }
        });

        EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
            @Override
            public void documentChanged(DocumentEvent event) {
                VirtualFile file = FileDocumentManager.getInstance().getFile(event.getDocument());
                if (file != null && isRelevantConfigPath(file.getPath())) {
                    scheduleAutoRefresh();
                }
            }
        }, project);
    }

    private void scheduleAutoRefresh() {
        SwingUtilities.invokeLater(() -> {
            statusLabel.setText("Config file changed. Refreshing...");
            autoRefreshTimer.restart();
        });
    }

    private static boolean isRelevantConfigChange(VFileEvent event) {
        String path = event.getPath();
        if (path != null && AppConfigLocalConfigService.isManagedLocalConfigPath(path)) {
            return true;
        }
        if (path == null || isIgnoredPath(path)) {
            return false;
        }
        return isRelevantConfigPath(path);
    }

    private static boolean isRelevantConfigPath(String path) {
        if (AppConfigLocalConfigService.isManagedLocalConfigPath(path)) {
            return true;
        }
        if (path == null || isIgnoredPath(path)) {
            return false;
        }
        int slashIndex = path.lastIndexOf('/');
        String fileName = slashIndex >= 0 ? path.substring(slashIndex + 1) : path;
        return CONFIG_FILE_PATTERN.matcher(fileName).matches();
    }

    private static boolean isIgnoredPath(String path) {
        String normalizedPath = path.toLowerCase(Locale.ROOT);
        return normalizedPath.contains("/build/")
            || normalizedPath.contains("/out/")
            || normalizedPath.contains("/target/")
            || normalizedPath.contains("/.gradle/")
            || normalizedPath.contains("/.idea/");
    }

    private JComponent createEmptyPanel() {
        JPanel emptyPanel = new JPanel(new BorderLayout());
        JLabel emptyLabel = new JLabel("No application config files found", JLabel.CENTER);
        emptyLabel.setForeground(new JBColor(0x6B7280, 0xA8ADB5));
        emptyPanel.add(emptyLabel, BorderLayout.CENTER);
        return emptyPanel;
    }

    private void refresh() {
        statusLabel.setText("Scanning application config files...");
        summaryLabel.setText("Scanning...");
        rootNode.removeAllChildren();
        treeModel.reload();
        centerLayout.show(centerPanel, TREE_VIEW);

        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            List<AppConfigScanner.ModuleConfigFiles> modules = AppConfigScanner.scan(project);
            invokeWriteSafeUi(() -> showResults(modules));
        });
    }

    private void showResults(List<AppConfigScanner.ModuleConfigFiles> modules) {
        rootNode.removeAllChildren();
        AppConfigEditorFileRegistry.reloadOpenEditors(project, modules);

        int fileCount = 0;
        for (AppConfigScanner.ModuleConfigFiles module : modules) {
            DefaultMutableTreeNode moduleNode = new DefaultMutableTreeNode(new ModuleNode(module));
            rootNode.add(moduleNode);

            for (AppConfigScanner.ConfigFile configFile : module.files()) {
                fileCount++;
                moduleNode.add(new DefaultMutableTreeNode(new ConfigFileNode(module, configFile)));
            }
        }

        treeModel.reload();

        summaryLabel.setText(modules.size() + " modules / " + fileCount + " files");
        statusLabel.setText(fileCount == 0 ? "No config files found." : "Ready");
        centerLayout.show(centerPanel, fileCount == 0 ? EMPTY_VIEW : TREE_VIEW);
        updateLocalConfigToggle();
        ensureEnabledLocalConfigsAttached(modules);
    }

    private void ensureEnabledLocalConfigsAttached(List<AppConfigScanner.ModuleConfigFiles> modules) {
        for (AppConfigScanner.ModuleConfigFiles module : modules) {
            if (!AppConfigLocalConfigService.isLocalConfigEnabled(project, module.moduleName())) {
                continue;
            }
            try {
                AppConfigLocalConfigService.createLocalConfig(project, module);
                AppConfigRunConfigurationService.Result result = AppConfigRunConfigurationService.attachLocalConfig(
                    project,
                    module,
                    AppConfigLocalConfigService.localConfigUri(project, module.moduleName())
                );
                if (result.updated() > 0) {
                    statusLabel.setText(result.statusText());
                }
            } catch (Exception exception) {
                statusLabel.setText("Could not attach local config: " + exception.getMessage());
            }
        }
    }

    private void openConfigFileAt(MouseEvent event) {
        if (!SwingUtilities.isLeftMouseButton(event)) {
            return;
        }

        int row = tree.getRowForLocation(event.getX(), event.getY());
        if (row < 0) {
            return;
        }

        DefaultMutableTreeNode node = (DefaultMutableTreeNode) tree.getPathForRow(row).getLastPathComponent();
        Object userObject = node.getUserObject();
        if (userObject instanceof ConfigFileNode configFileNode) {
            openInAppConfigEditor(configFileNode.configFile());
        } else if (userObject instanceof ModuleNode moduleNode) {
            openMergedModuleEditor(moduleNode.module());
        }
    }

    private void toggleLocalConfigForSelection() {
        if (updatingLocalConfigToggle) {
            return;
        }

        AppConfigScanner.ModuleConfigFiles module = selectedModule();
        if (module == null) {
            statusLabel.setText("Select a module or config file first.");
            updateLocalConfigToggle();
            return;
        }

        if (localConfigToggle.isSelected()) {
            useLocalConfig(module);
        } else {
            disableLocalConfig(module);
        }
    }

    private void useLocalConfig(AppConfigScanner.ModuleConfigFiles module) {
        try {
            boolean alreadyExists = AppConfigLocalConfigService.localConfigVirtualFile(project, module.moduleName()) != null;
            AppConfigLocalConfigService.createLocalConfig(project, module);
            AppConfigRunConfigurationService.Result result = AppConfigRunConfigurationService.attachLocalConfig(
                project,
                module,
                AppConfigLocalConfigService.localConfigUri(project, module.moduleName())
            );
            String localStatus = alreadyExists ? "Using existing local config" : "Created and using local config";
            statusLabel.setText(localStatus + ". " + result.statusText());
            refreshAndOpenModule(module.moduleName());
        } catch (Exception exception) {
            statusLabel.setText("Could not use local config: " + exception.getMessage());
            updateLocalConfigToggle();
        }
    }

    private void disableLocalConfig(AppConfigScanner.ModuleConfigFiles module) {
        int choice = Messages.showYesNoCancelDialog(
            project,
            "Disable local config for " + module.moduleName() + "?\n\nDo you also want to delete the stored local config file?",
            "Disable Local Config",
            "Disable and Delete",
            "Disable Only",
            "Cancel",
            Messages.getQuestionIcon()
        );
        if (choice == Messages.CANCEL) {
            updateLocalConfigToggle();
            return;
        }

        boolean deleteFile = choice == Messages.YES;
        try {
            AppConfigLocalConfigService.disableLocalConfig(project, module.moduleName(), deleteFile);
            AppConfigRunConfigurationService.Result result = AppConfigRunConfigurationService.detachLocalConfig(
                project,
                module,
                AppConfigLocalConfigService.localConfigUri(project, module.moduleName())
            );
            statusLabel.setText((deleteFile ? "Local config disabled and deleted. " : "Local config disabled. ")
                + result.statusText());
            refreshAndOpenModule(module.moduleName());
        } catch (Exception exception) {
            statusLabel.setText("Could not disable local config: " + exception.getMessage());
            updateLocalConfigToggle();
        }
    }

    private void refreshAndOpenModule(String moduleName) {
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            List<AppConfigScanner.ModuleConfigFiles> modules = AppConfigScanner.scan(project);
            invokeWriteSafeUi(() -> {
                showResults(modules);
                modules.stream()
                    .filter(refreshedModule -> refreshedModule.moduleName().equals(moduleName))
                    .findFirst()
                    .ifPresent(this::openMergedModuleEditor);
            });
        });
    }

    private void invokeWriteSafeUi(Runnable runnable) {
        ApplicationManager.getApplication().invokeLater(runnable, ModalityState.defaultModalityState());
    }

    private void updateLocalConfigToggle() {
        AppConfigScanner.ModuleConfigFiles module = selectedModule();
        boolean enabled = module != null
            && AppConfigLocalConfigService.isLocalConfigEnabled(project, module.moduleName());
        updatingLocalConfigToggle = true;
        try {
            localConfigToggle.setEnabled(module != null);
            localConfigToggle.setSelected(enabled);
            localConfigToggle.setLocalEnabled(enabled);
        } finally {
            updatingLocalConfigToggle = false;
        }
    }

    private AppConfigScanner.ModuleConfigFiles selectedModule() {
        var selectionPath = tree.getSelectionPath();
        if (selectionPath == null) {
            return null;
        }

        DefaultMutableTreeNode node = (DefaultMutableTreeNode) selectionPath.getLastPathComponent();
        Object userObject = node.getUserObject();
        if (userObject instanceof ModuleNode moduleNode) {
            return moduleNode.module();
        }
        if (userObject instanceof ConfigFileNode configFileNode) {
            return configFileNode.module();
        }
        return null;
    }

    private void openInAppConfigEditor(AppConfigScanner.ConfigFile configFile) {
        FileEditorManager.getInstance(project)
            .openFile(AppConfigEditorFileRegistry.editorFile(project, configFile), true);
        statusLabel.setText("Opened " + configFile.fileName());
    }

    private void openMergedModuleEditor(AppConfigScanner.ModuleConfigFiles module) {
        var editorFile = AppConfigEditorFileRegistry.moduleEditorFile(project, module);
        AppConfigFileEditor openEditor = AppConfigEditorFileRegistry.openEditor(editorFile);
        if (openEditor != null) {
            openEditor.showMergedModule(module);
        }
        FileEditorManager.getInstance(project)
            .openFile(editorFile, true);
        statusLabel.setText("Opened merged config for " + module.moduleName());
    }

    private record ModuleNode(AppConfigScanner.ModuleConfigFiles module) {
        @Override
        public String toString() {
            String activeProfiles = activeProfiles().isEmpty()
                ? ""
                : "   active: " + String.join(", ", activeProfiles());
            String local = hasLocalConfig() ? "   USING LOCAL" : "";
            return module.moduleName() + "   " + module.files().size() + " file(s)" + activeProfiles + local;
        }

        private List<String> activeProfiles() {
            return module.files().stream()
                .flatMap(file -> file.activeProfiles().stream())
                .distinct()
                .toList();
        }

        private boolean hasLocalConfig() {
            return module.files().stream().anyMatch(AppConfigScanner.ConfigFile::isLocalConfigFile);
        }
    }

    private record ConfigFileNode(AppConfigScanner.ModuleConfigFiles module, AppConfigScanner.ConfigFile configFile) {
        @Override
        public String toString() {
            String profile = configFile.profileName() == null ? "" : " [" + configFile.profileName() + "]";
            String active = configFile.isLocalConfigFile()
                ? "   LOCAL SOURCE"
                : configFile.isActiveProfileFile() ? "   ACTIVE" : "";
            return configFile.fileName() + profile + active + "   " + configFile.relativePath();
        }
    }

    private static final class ConfigTreeCellRenderer extends DefaultTreeCellRenderer {
        @Override
        public Component getTreeCellRendererComponent(
            JTree tree,
            Object value,
            boolean selected,
            boolean expanded,
            boolean leaf,
            int row,
            boolean hasFocus
        ) {
            Component component = super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, hasFocus);
            Object userObject = ((DefaultMutableTreeNode) value).getUserObject();
            if (userObject instanceof ModuleNode node) {
                component.setFont(component.getFont().deriveFont(Font.BOLD));
                if (!selected) {
                    component.setForeground(node.hasLocalConfig()
                        ? new JBColor(0x7A4D00, 0xF5C36A)
                        : new JBColor(0x2457A6, 0x8AB4F8));
                }
            } else if (userObject instanceof ConfigFileNode node && node.configFile().isLocalConfigFile()) {
                component.setFont(component.getFont().deriveFont(Font.BOLD));
                if (!selected) {
                    component.setForeground(new JBColor(0x7A4D00, 0xF5C36A));
                }
            } else if (userObject instanceof ConfigFileNode node && node.configFile().isActiveProfileFile()) {
                component.setFont(component.getFont().deriveFont(Font.BOLD));
                if (!selected) {
                    component.setForeground(new JBColor(0x1B7F3A, 0x6EDE8A));
                }
            } else if (userObject instanceof ConfigFileNode) {
                component.setFont(component.getFont().deriveFont(Font.PLAIN));
                if (!selected) {
                    component.setForeground(new JBColor(0x303134, 0xBBBBBB));
                }
            }
            component.setPreferredSize(null);
            return component;
        }
    }

    private static final class LocalConfigToggle extends JToggleButton {
        private boolean localEnabled;
        private boolean hovering;

        LocalConfigToggle() {
            setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
            setContentAreaFilled(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
            setPreferredSize(new Dimension(144, 32));
            setMinimumSize(new Dimension(112, 32));
            setMaximumSize(new Dimension(220, 32));
            setToolTipText("Toggle external local config for the selected module");
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent event) {
                    hovering = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent event) {
                    hovering = false;
                    repaint();
                }
            });
        }

        void setLocalEnabled(boolean localEnabled) {
            this.localEnabled = localEnabled;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int width = getWidth();
                int height = getHeight();
                int arc = height - 2;
                boolean enabled = isEnabled();

                Color background = localEnabled
                    ? new JBColor(0xE7F5EC, 0x263F2E)
                    : new JBColor(0xF4F4F5, 0x323438);
                Color border = localEnabled
                    ? new JBColor(0x5FB97A, 0x65C987)
                    : new JBColor(0xC7C9CC, 0x5A5D63);
                Color knob = localEnabled
                    ? new JBColor(0x2E9D53, 0x79D991)
                    : new JBColor(0xFFFFFF, 0xB8BDC7);
                Color text = localEnabled
                    ? new JBColor(0x166534, 0xB7F3C8)
                    : new JBColor(0x3F444A, 0xD1D5DB);

                if (!enabled) {
                    background = new JBColor(0xF7F7F8, 0x2C2D30);
                    border = new JBColor(0xD8DADF, 0x44474D);
                    knob = new JBColor(0xECEEF2, 0x686C73);
                    text = new JBColor(0x8A9099, 0x777B82);
                } else if (hovering) {
                    background = localEnabled
                        ? new JBColor(0xDCF2E4, 0x2D4B37)
                        : new JBColor(0xECEEF1, 0x3A3D42);
                }

                g.setColor(background);
                g.fillRoundRect(0, 0, width - 1, height - 1, arc, arc);
                g.setColor(border);
                g.drawRoundRect(0, 0, width - 1, height - 1, arc, arc);

                int trackX = 10;
                int trackY = 8;
                int trackWidth = width < 128 ? 30 : 34;
                int trackHeight = 16;
                int trackArc = trackHeight;
                Color track = localEnabled
                    ? new JBColor(0xC8EDD4, 0x345B3F)
                    : new JBColor(0xE1E3E7, 0x4A4E55);
                g.setColor(track);
                g.fillRoundRect(trackX, trackY, trackWidth, trackHeight, trackArc, trackArc);

                int knobSize = 12;
                int knobX = localEnabled ? trackX + trackWidth - knobSize - 2 : trackX + 2;
                int knobY = trackY + 2;
                g.setColor(knob);
                g.fillOval(knobX, knobY, knobSize, knobSize);

                String label = width < 128
                    ? (localEnabled ? "ON" : "OFF")
                    : (localEnabled ? "Local ON" : "Local OFF");
                g.setFont(getFont().deriveFont(Font.BOLD, getFont().getSize2D()));
                FontMetrics metrics = g.getFontMetrics();
                int textX = width < 128 ? 48 : 52;
                int textY = (height - metrics.getHeight()) / 2 + metrics.getAscent();
                g.setColor(text);
                g.drawString(label, textX, textY);
            } finally {
                g.dispose();
            }
        }
    }
}
