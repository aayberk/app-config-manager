package com.appconfigmanager.intellij;

import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.beans.PropertyChangeListener;
import java.beans.PropertyChangeSupport;
import java.util.List;

final class AppConfigFileEditor extends UserDataHolderBase implements FileEditor {
    private final Project project;
    private final VirtualFile file;
    private final VirtualFile originalFile;
    private final AppConfigScanner.ModuleConfigFiles module;
    private final JPanel component = new JPanel(new BorderLayout());
    private final PropertyChangeSupport propertyChangeSupport = new PropertyChangeSupport(this);
    private final AppConfigEditorPanel editorPanel;

    AppConfigFileEditor(
        Project project,
        VirtualFile file,
        VirtualFile originalFile,
        AppConfigScanner.ModuleConfigFiles module
    ) {
        this.project = project;
        this.file = file;
        this.originalFile = originalFile;
        this.module = module;
        this.editorPanel = new AppConfigEditorPanel(
            project,
            () -> propertyChangeSupport.firePropertyChange("modified", null, null)
        );
        component.add(editorPanel.getContent(), BorderLayout.CENTER);
        AppConfigEditorFileRegistry.register(file, this);

        if (module != null) {
            showMergedModule(module);
            return;
        }

        AppConfigScanner.ModuleConfigFiles fileModule = AppConfigScanner.findModuleForFile(project, originalFile);
        if (fileModule != null) {
            AppConfigScanner.ConfigFile selectedConfig = fileModule.files().stream()
                .filter(configFile -> configFile.virtualFile().equals(originalFile))
                .findFirst()
                .orElse(null);
            if (selectedConfig != null) {
                editorPanel.showConfig(fileModule, selectedConfig);
            }
        }
    }

    void showMergedModule(AppConfigScanner.ModuleConfigFiles module) {
        editorPanel.showMergedModule(module);
    }

    void reloadFromModules(List<AppConfigScanner.ModuleConfigFiles> modules) {
        if (!editorPanel.canReloadFromExternalChange()) {
            return;
        }

        if (module != null) {
            modules.stream()
                .filter(refreshedModule -> refreshedModule.moduleName().equals(module.moduleName()))
                .findFirst()
                .ifPresent(editorPanel::showMergedModule);
            return;
        }

        if (originalFile == null) {
            return;
        }

        for (AppConfigScanner.ModuleConfigFiles refreshedModule : modules) {
            for (AppConfigScanner.ConfigFile configFile : refreshedModule.files()) {
                if (configFile.virtualFile().equals(originalFile)) {
                    editorPanel.showConfig(refreshedModule, configFile);
                    return;
                }
            }
        }
    }

    boolean belongsTo(Project candidateProject) {
        return project.equals(candidateProject);
    }

    @Override
    public @NotNull JComponent getComponent() {
        return component;
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return editorPanel.getPreferredFocusedComponent();
    }

    @Override
    public @NotNull String getName() {
        return "App Config";
    }

    @Override
    public void setState(@NotNull FileEditorState state) {
    }

    @Override
    public boolean isModified() {
        return editorPanel.isModified();
    }

    @Override
    public boolean isValid() {
        return file.isValid() && (module != null || (originalFile != null && originalFile.isValid()));
    }

    @Override
    public void addPropertyChangeListener(@NotNull PropertyChangeListener listener) {
        propertyChangeSupport.addPropertyChangeListener(listener);
    }

    @Override
    public void removePropertyChangeListener(@NotNull PropertyChangeListener listener) {
        propertyChangeSupport.removePropertyChangeListener(listener);
    }

    @Override
    public @Nullable VirtualFile getFile() {
        return file;
    }

    @Override
    public void dispose() {
        editorPanel.dispose();
        AppConfigEditorFileRegistry.remove(project, file);
    }
}
