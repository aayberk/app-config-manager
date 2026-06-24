package com.appconfigmanager.intellij;

import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AppConfigRunConfigurationService {
    private static final String IMPORT_PROPERTY_NAME = "spring.config.import";
    private static final String ADDITIONAL_LOCATION_PROPERTY_NAME = "spring.config.additional-location";
    private static final String ADDITIONAL_LOCATION_ENV_NAME = "SPRING_CONFIG_ADDITIONAL_LOCATION";
    private static final String ACTIVE_PROFILE_PROPERTY_NAME = "spring.profiles.active";
    private static final String PREVIOUS_ACTIVE_PROFILE_KEY_PREFIX =
        "appConfigManager.localConfig.previousActiveProfiles.";

    private AppConfigRunConfigurationService() {
    }

    static Result attachLocalConfig(
        Project project,
        AppConfigScanner.ModuleConfigFiles module,
        String localConfigLocationUri
    ) {
        String optionValue = optionalValue(localConfigLocationUri);
        List<RunnerAndConfigurationSettings> targetSettings = targetSettings(project, module);
        int updated = 0;
        int alreadyConfigured = 0;
        int unsupported = 0;
        List<String> names = new ArrayList<>();

        for (RunnerAndConfigurationSettings settings : targetSettings) {
            RunConfiguration configuration = settings.getConfiguration();
            VmOptionsAccess vmOptionsAccess = vmOptionsAccess(configuration);
            EnvVariablesAccess envVariablesAccess = envVariablesAccess(configuration);
            BootParametersAccess bootParametersAccess = bootParametersAccess(configuration);
            if (vmOptionsAccess == null && envVariablesAccess == null && bootParametersAccess == null) {
                unsupported++;
                continue;
            }

            String currentOptions = vmOptionsAccess == null ? "" : vmOptionsAccess.get();
            String updatedOptions = vmOptionsAccess == null
                ? currentOptions
                : addLocalConfigVmOption(project, settings, currentOptions, optionValue);
            Map<String, String> currentEnv = envVariablesAccess == null ? Map.of() : envVariablesAccess.get();
            Map<String, String> updatedEnv = envVariablesAccess == null
                ? currentEnv
                : addLocalConfigEnv(currentEnv, optionValue);
            List<Object> currentBootParameters = bootParametersAccess == null ? List.of() : bootParametersAccess.get();
            String currentBootParametersSignature = bootParametersSignature(currentBootParameters);
            List<Object> updatedBootParameters = bootParametersAccess == null
                ? currentBootParameters
                : addLocalConfigBootParameter(bootParametersAccess, currentBootParameters, optionValue);
            String updatedBootParametersSignature = bootParametersSignature(updatedBootParameters);

            boolean vmUnchanged = vmOptionsAccess == null
                || updatedOptions.equals(currentOptions == null ? "" : currentOptions.trim());
            boolean envUnchanged = envVariablesAccess == null || updatedEnv.equals(currentEnv);
            boolean bootParametersUnchanged = bootParametersAccess == null
                || updatedBootParametersSignature.equals(currentBootParametersSignature);
            if (vmUnchanged && envUnchanged && bootParametersUnchanged) {
                alreadyConfigured++;
                continue;
            }

            String finalUpdatedOptions = updatedOptions;
            Map<String, String> finalUpdatedEnv = updatedEnv;
            List<Object> finalUpdatedBootParameters = updatedBootParameters;
            WriteCommandAction.runWriteCommandAction(project, () -> {
                if (vmOptionsAccess != null) {
                    vmOptionsAccess.set(finalUpdatedOptions);
                }
                if (envVariablesAccess != null) {
                    envVariablesAccess.set(finalUpdatedEnv);
                }
                if (bootParametersAccess != null) {
                    bootParametersAccess.set(finalUpdatedBootParameters);
                }
            });
            updated++;
            names.add(settings.getName());
        }

        return new Result(updated, alreadyConfigured, unsupported, names);
    }

    static Result detachLocalConfig(
        Project project,
        AppConfigScanner.ModuleConfigFiles module,
        String localConfigLocationUri
    ) {
        String optionValue = optionalValue(localConfigLocationUri);
        List<RunnerAndConfigurationSettings> targetSettings = RunManager.getInstance(project).getAllSettings();
        int updated = 0;
        int unsupported = 0;
        List<String> names = new ArrayList<>();

        for (RunnerAndConfigurationSettings settings : targetSettings) {
            RunConfiguration configuration = settings.getConfiguration();
            VmOptionsAccess vmOptionsAccess = vmOptionsAccess(configuration);
            EnvVariablesAccess envVariablesAccess = envVariablesAccess(configuration);
            BootParametersAccess bootParametersAccess = bootParametersAccess(configuration);
            if (vmOptionsAccess == null && envVariablesAccess == null && bootParametersAccess == null) {
                unsupported++;
                continue;
            }

            String currentOptions = vmOptionsAccess == null ? "" : vmOptionsAccess.get();
            String updatedOptions = vmOptionsAccess == null
                ? currentOptions
                : removeLocalConfigVmOption(project, settings, currentOptions, optionValue);
            Map<String, String> currentEnv = envVariablesAccess == null ? Map.of() : envVariablesAccess.get();
            Map<String, String> updatedEnv = envVariablesAccess == null
                ? currentEnv
                : removeLocalConfigEnv(currentEnv, optionValue);
            List<Object> currentBootParameters = bootParametersAccess == null ? List.of() : bootParametersAccess.get();
            String currentBootParametersSignature = bootParametersSignature(currentBootParameters);
            List<Object> updatedBootParameters = bootParametersAccess == null
                ? currentBootParameters
                : removeLocalConfigBootParameter(currentBootParameters, optionValue);
            String updatedBootParametersSignature = bootParametersSignature(updatedBootParameters);

            boolean vmUnchanged = vmOptionsAccess == null
                || updatedOptions.equals(currentOptions == null ? "" : currentOptions.trim());
            boolean envUnchanged = envVariablesAccess == null || updatedEnv.equals(currentEnv);
            boolean bootParametersUnchanged = bootParametersAccess == null
                || updatedBootParametersSignature.equals(currentBootParametersSignature);
            if (vmUnchanged && envUnchanged && bootParametersUnchanged) {
                continue;
            }

            String finalUpdatedOptions = updatedOptions;
            Map<String, String> finalUpdatedEnv = updatedEnv;
            List<Object> finalUpdatedBootParameters = updatedBootParameters;
            WriteCommandAction.runWriteCommandAction(project, () -> {
                if (vmOptionsAccess != null) {
                    vmOptionsAccess.set(finalUpdatedOptions);
                }
                if (envVariablesAccess != null) {
                    envVariablesAccess.set(finalUpdatedEnv);
                }
                if (bootParametersAccess != null) {
                    bootParametersAccess.set(finalUpdatedBootParameters);
                }
            });
            updated++;
            names.add(settings.getName());
        }

        return new Result(updated, 0, unsupported, names);
    }

    private static List<RunnerAndConfigurationSettings> targetSettings(
        Project project,
        AppConfigScanner.ModuleConfigFiles module
    ) {
        RunManager runManager = RunManager.getInstance(project);
        List<RunnerAndConfigurationSettings> matching = runManager.getAllSettings().stream()
            .filter(settings -> belongsToModule(project, settings.getConfiguration(), module.moduleName()))
            .toList();
        if (!matching.isEmpty()) {
            return matching;
        }

        RunnerAndConfigurationSettings selectedConfiguration = runManager.getSelectedConfiguration();
        if (selectedConfiguration != null) {
            return List.of(selectedConfiguration);
        }
        return List.of();
    }

    private static boolean belongsToModule(Project project, RunConfiguration configuration, String moduleName) {
        Object configurationModule = invokeNoArg(configuration, "getConfigurationModule");
        if (configurationModule == null) {
            return false;
        }

        Object module = invokeNoArg(configurationModule, "getModule");
        if (module instanceof Module intellijModule) {
            return moduleName.equals(AppConfigScanner.displayModuleName(intellijModule, project));
        }

        Object rawModuleName = invokeNoArg(configurationModule, "getModuleName");
        return rawModuleName instanceof String name && moduleName.equals(name);
    }

    private static VmOptionsAccess vmOptionsAccess(RunConfiguration configuration) {
        VmOptionsAccess directAccess = directVmOptionsAccess(configuration);
        if (directAccess != null) {
            return directAccess;
        }

        Object options = invokeNoArg(configuration, "getOptions");
        if (options == null) {
            return null;
        }
        return directVmOptionsAccess(options);
    }

    private static EnvVariablesAccess envVariablesAccess(RunConfiguration configuration) {
        EnvVariablesAccess directAccess = directEnvVariablesAccess(configuration);
        if (directAccess != null) {
            return directAccess;
        }

        Object options = invokeNoArg(configuration, "getOptions");
        if (options == null) {
            return null;
        }
        return directEnvVariablesAccess(options);
    }

    private static BootParametersAccess bootParametersAccess(RunConfiguration configuration) {
        BootParametersAccess directAccess = directBootParametersAccess(configuration);
        if (directAccess != null) {
            return directAccess;
        }

        Object options = invokeNoArg(configuration, "getOptions");
        if (options == null) {
            return null;
        }
        return directBootParametersAccess(options);
    }

    private static VmOptionsAccess directVmOptionsAccess(Object target) {
        for (String getterName : List.of("getVMParameters", "getVmParameters", "getVMOptions", "getVmOptions")) {
            Method getter = method(target.getClass(), getterName);
            if (getter == null || !String.class.equals(getter.getReturnType())) {
                continue;
            }

            String suffix = getterName.substring(3);
            for (String setterName : List.of("set" + suffix, "setVMParameters", "setVmParameters", "setVMOptions", "setVmOptions")) {
                Method setter = method(target.getClass(), setterName, String.class);
                if (setter != null) {
                    return new VmOptionsAccess(target, getter, setter);
                }
            }
        }
        return null;
    }

    private static EnvVariablesAccess directEnvVariablesAccess(Object target) {
        for (String getterName : List.of("getEnvs", "getEnvironmentVariables")) {
            Method getter = method(target.getClass(), getterName);
            if (getter == null || !Map.class.isAssignableFrom(getter.getReturnType())) {
                continue;
            }

            for (String setterName : List.of("setEnvs", "setEnvironmentVariables")) {
                Method setter = method(target.getClass(), setterName, Map.class);
                if (setter != null) {
                    return new EnvVariablesAccess(target, getter, setter);
                }
            }
        }
        return null;
    }

    private static BootParametersAccess directBootParametersAccess(Object target) {
        for (String getterName : List.of("getAdditionalParameters", "getAdditionalParameter")) {
            Method getter = method(target.getClass(), getterName);
            if (getter == null || !List.class.isAssignableFrom(getter.getReturnType())) {
                continue;
            }

            for (String setterName : List.of("setAdditionalParameters", "setAdditionalParameter")) {
                Method setter = method(target.getClass(), setterName, List.class);
                if (setter != null) {
                    Class<?> parameterClass = bootParameterClass(target);
                    if (parameterClass != null) {
                        return new BootParametersAccess(target, getter, setter, parameterClass);
                    }
                }
            }
        }
        return null;
    }

    private static Class<?> bootParameterClass(Object target) {
        try {
            return Class.forName(
                "com.intellij.spring.boot.run.SpringBootAdditionalParameter",
                true,
                target.getClass().getClassLoader()
            );
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String addLocalConfigVmOption(
        Project project,
        RunnerAndConfigurationSettings settings,
        String currentOptions,
        String optionValue
    ) {
        String updatedOptions = currentOptions == null ? "" : currentOptions.trim();
        updatedOptions = removeSpringConfigOption(updatedOptions, IMPORT_PROPERTY_NAME, optionValue);
        updatedOptions = addSpringConfigOption(updatedOptions, ADDITIONAL_LOCATION_PROPERTY_NAME, optionValue);
        return restoreProfileChangedByPreviousLocalMode(project, settings, updatedOptions);
    }

    private static String removeLocalConfigVmOption(
        Project project,
        RunnerAndConfigurationSettings settings,
        String currentOptions,
        String optionValue
    ) {
        String updatedOptions = currentOptions == null ? "" : currentOptions.trim();
        updatedOptions = removeSpringConfigOption(updatedOptions, IMPORT_PROPERTY_NAME, optionValue);
        updatedOptions = removeSpringConfigOption(updatedOptions, ADDITIONAL_LOCATION_PROPERTY_NAME, optionValue);
        return restoreProfileChangedByPreviousLocalMode(project, settings, updatedOptions);
    }

    private static Map<String, String> addLocalConfigEnv(Map<String, String> currentEnv, String optionValue) {
        return setEnvListValue(currentEnv, optionValue);
    }

    private static Map<String, String> removeLocalConfigEnv(Map<String, String> currentEnv, String optionValue) {
        return removeEnvListValue(currentEnv, optionValue);
    }

    private static Map<String, String> setEnvListValue(Map<String, String> currentEnv, String optionValue) {
        Map<String, String> updatedEnv = new LinkedHashMap<>(currentEnv);
        Set<String> values = envListValues(updatedEnv.get(ADDITIONAL_LOCATION_ENV_NAME));
        values.add(optionValue);
        updatedEnv.put(ADDITIONAL_LOCATION_ENV_NAME, String.join(",", values));
        return updatedEnv;
    }

    private static Map<String, String> removeEnvListValue(Map<String, String> currentEnv, String optionValue) {
        Map<String, String> updatedEnv = new LinkedHashMap<>(currentEnv);
        Set<String> values = envListValues(updatedEnv.get(ADDITIONAL_LOCATION_ENV_NAME));
        values.remove(optionValue);
        if (values.isEmpty()) {
            updatedEnv.remove(ADDITIONAL_LOCATION_ENV_NAME);
        } else {
            updatedEnv.put(ADDITIONAL_LOCATION_ENV_NAME, String.join(",", values));
        }
        return updatedEnv;
    }

    private static Set<String> envListValues(String value) {
        Set<String> values = new LinkedHashSet<>();
        if (value == null || value.isBlank()) {
            return values;
        }
        for (String part : value.split(",")) {
            String normalized = part.trim();
            if (!normalized.isEmpty()) {
                values.add(normalized);
            }
        }
        return values;
    }

    private static List<Object> addLocalConfigBootParameter(
        BootParametersAccess access,
        List<Object> currentParameters,
        String optionValue
    ) {
        List<Object> updatedParameters = removeLocalConfigBootParameter(currentParameters, optionValue);
        for (Object parameter : updatedParameters) {
            if (ADDITIONAL_LOCATION_PROPERTY_NAME.equals(bootParameterName(parameter))) {
                setBootParameterValue(parameter, addCommaValue(bootParameterValue(parameter), optionValue));
                setBootParameterEnabled(parameter, true);
                return updatedParameters;
            }
        }

        Object parameter = access.newParameter();
        setBootParameterName(parameter, ADDITIONAL_LOCATION_PROPERTY_NAME);
        setBootParameterValue(parameter, optionValue);
        setBootParameterEnabled(parameter, true);
        updatedParameters.add(parameter);
        return updatedParameters;
    }

    private static List<Object> removeLocalConfigBootParameter(
        List<Object> currentParameters,
        String optionValue
    ) {
        List<Object> updatedParameters = new ArrayList<>();

        for (Object parameter : currentParameters) {
            String name = bootParameterName(parameter);
            if (IMPORT_PROPERTY_NAME.equals(name) || ADDITIONAL_LOCATION_PROPERTY_NAME.equals(name)) {
                String updatedValue = removeCommaValue(bootParameterValue(parameter), optionValue);
                if (updatedValue == null || updatedValue.isBlank()) {
                    continue;
                }
                setBootParameterValue(parameter, updatedValue);
            }
            updatedParameters.add(parameter);
        }
        return updatedParameters;
    }

    private static String bootParametersSignature(List<Object> parameters) {
        List<String> parts = new ArrayList<>();
        for (Object parameter : parameters) {
            parts.add(bootParameterName(parameter) + "=" + bootParameterValue(parameter) + ":" + bootParameterEnabled(parameter));
        }
        return String.join("\n", parts);
    }

    private static String addCommaValue(String currentValue, String value) {
        Set<String> values = commaValues(currentValue);
        values.add(value);
        return String.join(",", values);
    }

    private static String removeCommaValue(String currentValue, String value) {
        Set<String> values = commaValues(currentValue);
        values.remove(value);
        return String.join(",", values);
    }

    private static Set<String> commaValues(String value) {
        Set<String> values = new LinkedHashSet<>();
        if (value == null || value.isBlank()) {
            return values;
        }
        for (String part : value.split(",")) {
            String normalized = part.trim();
            if (!normalized.isEmpty()) {
                values.add(normalized);
            }
        }
        return values;
    }

    private static String bootParameterName(Object parameter) {
        Object value = invokeNoArg(parameter, "getName");
        return value instanceof String text ? text : "";
    }

    private static void setBootParameterName(Object parameter, String name) {
        invokeSetter(parameter, "setName", String.class, name);
    }

    private static String bootParameterValue(Object parameter) {
        Object value = invokeNoArg(parameter, "getValue");
        return value instanceof String text ? text : "";
    }

    private static void setBootParameterValue(Object parameter, String value) {
        invokeSetter(parameter, "setValue", String.class, value);
    }

    private static boolean bootParameterEnabled(Object parameter) {
        Object value = invokeNoArg(parameter, "getEnabled");
        return value instanceof Boolean enabled ? enabled : true;
    }

    private static void setBootParameterEnabled(Object parameter, boolean enabled) {
        Method primitiveSetter = method(parameter.getClass(), "setEnabled", boolean.class);
        if (primitiveSetter != null) {
            invokeMethod(parameter, primitiveSetter, enabled);
            return;
        }
        invokeSetter(parameter, "setEnabled", Boolean.class, enabled);
    }

    private static String restoreProfileChangedByPreviousLocalMode(
        Project project,
        RunnerAndConfigurationSettings settings,
        String currentOptions
    ) {
        String previousActiveProfiles = previousActiveProfiles(project, settings);
        if (previousActiveProfiles != null) {
            PropertiesComponent.getInstance(project).unsetValue(previousActiveProfileKey(settings));
            return setSpringProperty(currentOptions, ACTIVE_PROFILE_PROPERTY_NAME, previousActiveProfiles);
        }
        return currentOptions == null ? "" : currentOptions.trim();
    }

    private static String optionalValue(String uri) {
        return "optional:" + uri;
    }

    private static String previousActiveProfiles(Project project, RunnerAndConfigurationSettings settings) {
        return PropertiesComponent.getInstance(project).getValue(previousActiveProfileKey(settings));
    }

    private static String previousActiveProfileKey(RunnerAndConfigurationSettings settings) {
        return PREVIOUS_ACTIVE_PROFILE_KEY_PREFIX + settings.getName();
    }

    private static String addSpringConfigOption(String currentOptions, String propertyName, String optionValue) {
        String normalizedOptions = currentOptions == null ? "" : currentOptions.trim();
        if (normalizedOptions.contains(optionValue)) {
            return normalizedOptions;
        }

        Matcher matcher = propertyPattern(propertyName).matcher(normalizedOptions);
        if (matcher.find()) {
            String existingValue = unquote(matcher.group(2));
            Set<String> values = new LinkedHashSet<>(List.of(existingValue.split(",")));
            values.add(optionValue);
            String replacement = matcher.group(1) + String.join(",", values);
            return matcher.replaceFirst(Matcher.quoteReplacement(replacement)).trim();
        }

        return (normalizedOptions + " " + propertyPrefix(propertyName) + optionValue).trim();
    }

    private static String setSpringProperty(String currentOptions, String propertyName, String propertyValue) {
        String normalizedOptions = currentOptions == null ? "" : currentOptions.trim();
        Matcher matcher = propertyPattern(propertyName).matcher(normalizedOptions);
        if (matcher.find()) {
            String replacement = matcher.group(1) + propertyValue;
            return matcher.replaceFirst(Matcher.quoteReplacement(replacement)).trim();
        }
        return (normalizedOptions + " " + propertyPrefix(propertyName) + propertyValue).trim();
    }

    private static String removeSpringConfigOption(String currentOptions, String propertyName, String optionValue) {
        String normalizedOptions = currentOptions == null ? "" : currentOptions.trim();
        Matcher matcher = propertyPattern(propertyName).matcher(normalizedOptions);
        if (!matcher.find()) {
            return normalizedOptions;
        }

        String existingValue = unquote(matcher.group(2));
        List<String> remainingValues = new ArrayList<>();
        for (String value : existingValue.split(",")) {
            String normalizedValue = value.trim();
            if (!normalizedValue.isEmpty() && !normalizedValue.equals(optionValue)) {
                remainingValues.add(normalizedValue);
            }
        }

        String replacement = remainingValues.isEmpty()
            ? ""
            : matcher.group(1) + String.join(",", remainingValues);
        return matcher.replaceFirst(Matcher.quoteReplacement(replacement)).replaceAll("\\s{2,}", " ").trim();
    }

    private static String propertyPrefix(String propertyName) {
        return "-D" + propertyName + "=";
    }

    private static Pattern propertyPattern(String propertyName) {
        return Pattern.compile("(-D" + Pattern.quote(propertyName) + "=)(\"[^\"]*\"|'[^']*'|\\S+)");
    }

    private static String unquote(String value) {
        if (value.length() >= 2
            && ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static Object invokeNoArg(Object target, String methodName) {
        Method method = method(target.getClass(), methodName);
        if (method == null) {
            return null;
        }
        try {
            return method.invoke(target);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void invokeSetter(Object target, String methodName, Class<?> parameterType, Object value) {
        Method method = method(target.getClass(), methodName, parameterType);
        if (method == null) {
            throw new IllegalStateException("Could not find method " + methodName + " on " + target.getClass().getName());
        }
        invokeMethod(target, method, value);
    }

    private static void invokeMethod(Object target, Method method, Object... args) {
        try {
            method.invoke(target, args);
        } catch (Exception exception) {
            throw new IllegalStateException("Could not call " + method.getName() + ": " + exception.getMessage(), exception);
        }
    }

    private static Method method(Class<?> targetClass, String methodName, Class<?>... parameterTypes) {
        try {
            Method method = targetClass.getMethod(methodName, parameterTypes);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    record Result(int updated, int alreadyConfigured, int unsupported, List<String> names) {
        String statusText() {
            if (updated > 0) {
                return "Run config updated: " + String.join(", ", names);
            }
            if (alreadyConfigured > 0) {
                return "Run config already contains local config location.";
            }
            if (unsupported > 0) {
                return "Local config created, but selected run config has no Spring Boot parameters, VM options, or environment field.";
            }
            return "Local config created, but no run configuration was found.";
        }
    }

    private record VmOptionsAccess(Object target, Method getter, Method setter) {
        String get() {
            try {
                Object value = getter.invoke(target);
                return value instanceof String text ? text : "";
            } catch (Exception ignored) {
                return "";
            }
        }

        void set(String value) {
            try {
                setter.invoke(target, value);
            } catch (Exception exception) {
                throw new IllegalStateException("Could not update VM options: " + exception.getMessage(), exception);
            }
        }
    }

    private record EnvVariablesAccess(Object target, Method getter, Method setter) {
        Map<String, String> get() {
            try {
                Object value = getter.invoke(target);
                if (value instanceof Map<?, ?> rawMap) {
                    Map<String, String> env = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                        if (entry.getKey() instanceof String key && entry.getValue() instanceof String rawValue) {
                            env.put(key, rawValue);
                        }
                    }
                    return env;
                }
                return Map.of();
            } catch (Exception ignored) {
                return Map.of();
            }
        }

        void set(Map<String, String> value) {
            try {
                setter.invoke(target, value);
            } catch (Exception exception) {
                throw new IllegalStateException("Could not update environment variables: " + exception.getMessage(), exception);
            }
        }
    }

    private record BootParametersAccess(Object target, Method getter, Method setter, Class<?> parameterClass) {
        List<Object> get() {
            try {
                Object value = getter.invoke(target);
                if (value instanceof List<?> rawList) {
                    return new ArrayList<>(rawList);
                }
                return new ArrayList<>();
            } catch (Exception ignored) {
                return new ArrayList<>();
            }
        }

        void set(List<Object> value) {
            try {
                setter.invoke(target, value);
            } catch (Exception exception) {
                throw new IllegalStateException("Could not update Spring Boot parameters: " + exception.getMessage(), exception);
            }
        }

        Object newParameter() {
            try {
                return parameterClass.getDeclaredConstructor().newInstance();
            } catch (Exception exception) {
                throw new IllegalStateException("Could not create Spring Boot parameter: " + exception.getMessage(), exception);
            }
        }
    }
}
