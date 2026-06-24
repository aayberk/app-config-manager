package com.appconfigmanager.intellij;

import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;

final class AppConfigOpenRequest {
    static final Key<VirtualFile> ORIGINAL_CONFIG_FILE = Key.create("app.config.manager.original.config.file");
    static final Key<AppConfigScanner.ModuleConfigFiles> MODULE_CONFIG_FILES =
        Key.create("app.config.manager.module.config.files");

    private AppConfigOpenRequest() {
    }
}
