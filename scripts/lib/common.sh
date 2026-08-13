#!/bin/sh

# Shared, side-effect-free helpers for Mnemo's beginner setup scripts.

mnemo_find_java_home() {
    if [ -n "${JAVA_HOME:-}" ] && [ -x "${JAVA_HOME}/bin/java" ]; then
        printf '%s\n' "$JAVA_HOME"
        return 0
    fi

    if command -v java >/dev/null 2>&1 && java -version >/dev/null 2>&1; then
        java_path=$(command -v java)
        if command -v realpath >/dev/null 2>&1; then
            java_path=$(realpath "$java_path")
        fi
        java_bin_dir=$(CDPATH= cd -- "$(dirname -- "$java_path")" 2>/dev/null && pwd)
        if [ -n "$java_bin_dir" ]; then
            CDPATH= cd -- "$java_bin_dir/.." 2>/dev/null && pwd
            return 0
        fi
    fi

    # Android Studio bundles a suitable runtime. These are the standard macOS
    # application locations; no system-wide Java installation is required.
    for studio_jbr in \
        "/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
        "$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home"
    do
        if [ -x "$studio_jbr/bin/java" ]; then
            printf '%s\n' "$studio_jbr"
            return 0
        fi
    done

    return 1
}

mnemo_java_major() {
    java_home=$1
    "$java_home/bin/java" -version 2>&1 | awk -F\" '
        /version/ {
            split($2, parts, ".")
            if (parts[1] == "1") print parts[2]; else print parts[1]
            exit
        }
    '
}

mnemo_sdk_from_local_properties() {
    properties_file=$1
    [ -f "$properties_file" ] || return 1
    sdk_line=$(sed -n 's/^sdk\.dir=//p' "$properties_file" | tail -n 1)
    [ -n "$sdk_line" ] || return 1
    printf '%s\n' "$sdk_line" | sed 's/\\ / /g; s/\\:/:/g; s/\\\\/\\/g'
}

mnemo_find_android_sdk() {
    local_properties=$1

    sdk_from_file=$(mnemo_sdk_from_local_properties "$local_properties" 2>/dev/null || true)
    if [ -n "$sdk_from_file" ] && [ -d "$sdk_from_file" ]; then
        printf '%s\n' "$sdk_from_file"
        return 0
    fi

    for sdk_candidate in \
        "${ANDROID_SDK_ROOT:-}" \
        "${ANDROID_HOME:-}" \
        "$HOME/Library/Android/sdk" \
        "$HOME/Android/Sdk"
    do
        if [ -n "$sdk_candidate" ] && [ -d "$sdk_candidate" ]; then
            printf '%s\n' "$sdk_candidate"
            return 0
        fi
    done

    return 1
}

mnemo_escape_properties_value() {
    printf '%s' "$1" | sed 's/\\/\\\\/g; s/:/\\:/g; s/ /\\ /g'
}
