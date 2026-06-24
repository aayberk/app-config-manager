package com.appconfigmanager.intellij;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.LightVirtualFile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class AppConfigEditorFileRegistry {
    private static final Map<Project, Map<String, LightVirtualFile>> FILES_BY_PROJECT = new HashMap<>();
    private static final Map<VirtualFile, AppConfigFileEditor> OPEN_EDITORS = new HashMap<>();

    private AppConfigEditorFileRegistry() {
    }

    static synchronized LightVirtualFile editorFile(Project project, AppConfigScanner.ConfigFile configFile) {
        Map<String, LightVirtualFile> filesByPath = FILES_BY_PROJECT.computeIfAbsent(project, ignored -> new HashMap<>());
        String path = configFile.virtualFile().getPath();
        LightVirtualFile editorFile = filesByPath.get(path);
        if (editorFile == null || !editorFile.isValid()) {
            editorFile = new LightVirtualFile(configFile.fileName() + " [App Config]");
            editorFile.putUserData(AppConfigOpenRequest.ORIGINAL_CONFIG_FILE, configFile.virtualFile());
            filesByPath.put(path, editorFile);
        }
        return editorFile;
    }

    static synchronized LightVirtualFile moduleEditorFile(
        Project project,
        AppConfigScanner.ModuleConfigFiles module
    ) {
        Map<String, LightVirtualFile> filesByPath = FILES_BY_PROJECT.computeIfAbsent(project, ignored -> new HashMap<>());
        String key = "module:" + module.moduleName();
        LightVirtualFile editorFile = filesByPath.get(key);
        if (editorFile == null || !editorFile.isValid()) {
            editorFile = new LightVirtualFile(module.moduleName() + " [Merged App Config]");
            editorFile.putUserData(AppConfigOpenRequest.MODULE_CONFIG_FILES, module);
            filesByPath.put(key, editorFile);
        } else {
            editorFile.putUserData(AppConfigOpenRequest.MODULE_CONFIG_FILES, module);
        }
        return editorFile;
    }

    static synchronized void remove(Project project, VirtualFile editorFile) {
        OPEN_EDITORS.remove(editorFile);
        Map<String, LightVirtualFile> filesByPath = FILES_BY_PROJECT.get(project);
        if (filesByPath == null) {
            return;
        }
        filesByPath.values().removeIf(file -> file.equals(editorFile));
        if (filesByPath.isEmpty()) {
            FILES_BY_PROJECT.remove(project);
        }
    }

    static synchronized void register(VirtualFile editorFile, AppConfigFileEditor editor) {
        OPEN_EDITORS.put(editorFile, editor);
    }

    static synchronized AppConfigFileEditor openEditor(VirtualFile editorFile) {
        return OPEN_EDITORS.get(editorFile);
    }

    static void reloadOpenEditors(Project project, List<AppConfigScanner.ModuleConfigFiles> modules) {
        List<AppConfigFileEditor> editors;
        synchronized (AppConfigEditorFileRegistry.class) {
            editors = new ArrayList<>(OPEN_EDITORS.values());
        }
        for (AppConfigFileEditor editor : editors) {
            if (editor.belongsTo(project)) {
                editor.reloadFromModules(modules);
            }
        }
    }
}
