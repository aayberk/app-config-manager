package com.appconfigmanager.intellij;

import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorPolicy;
import com.intellij.openapi.fileEditor.FileEditorProvider;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

public final class AppConfigFileEditorProvider implements FileEditorProvider, DumbAware {
    @Override
    public boolean accept(@NotNull Project project, @NotNull VirtualFile file) {
        return file.getUserData(AppConfigOpenRequest.ORIGINAL_CONFIG_FILE) != null
            || file.getUserData(AppConfigOpenRequest.MODULE_CONFIG_FILES) != null;
    }

    @Override
    public @NotNull FileEditor createEditor(@NotNull Project project, @NotNull VirtualFile file) {
        VirtualFile originalFile = file.getUserData(AppConfigOpenRequest.ORIGINAL_CONFIG_FILE);
        AppConfigScanner.ModuleConfigFiles module = file.getUserData(AppConfigOpenRequest.MODULE_CONFIG_FILES);
        if (module == null && originalFile == null) {
            throw new IllegalStateException("Missing App Config editor target.");
        }
        return new AppConfigFileEditor(project, file, originalFile, module);
    }

    @Override
    public @NotNull String getEditorTypeId() {
        return "app-config-effective-editor";
    }

    @Override
    public @NotNull FileEditorPolicy getPolicy() {
        return FileEditorPolicy.HIDE_DEFAULT_EDITOR;
    }
}
