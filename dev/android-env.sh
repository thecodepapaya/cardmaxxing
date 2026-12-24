# shellcheck shell=sh
# Finds the JDK and Android SDK installed on this machine for the app's Gradle build. POSIX sh, meant to be
# sourced (dev/dev.sh, the Makefile's app targets, or by hand from the repo root, bash or zsh: `. dev/android-env.sh`).
#
# JAVA_HOME and ANDROID_HOME from the environment win; otherwise the standard install locations are tried.
# Nothing is ever installed: a missing piece is an error (status 1) that names it. GRADLE_USER_HOME is left alone
# (Gradle's default is ~/.gradle).

_ae_fail() { echo "android-env: $*" >&2; return 1; }

_ae_java() {
  if [ -n "${JAVA_HOME:-}" ]; then
    [ -x "$JAVA_HOME/bin/java" ] || _ae_fail "JAVA_HOME=$JAVA_HOME has no bin/java"
    return
  fi
  # Android Studio's own JDK first: it is the one the IDE builds this project with.
  for _ae_d in \
    "/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
    "$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
    /opt/android-studio/jbr "$HOME/android-studio/jbr" \
    /usr/lib/jvm/java-25-openjdk /usr/lib/jvm/java-25-openjdk-amd64 /usr/lib/jvm/java-25-openjdk-arm64; do
    if [ -x "$_ae_d/bin/java" ]; then JAVA_HOME=$_ae_d; return 0; fi
  done
  if [ -x /usr/libexec/java_home ] && _ae_d=$(/usr/libexec/java_home -v 25 2>/dev/null); then
    JAVA_HOME=$_ae_d; return 0
  fi
  _ae_fail "no JDK found: install Android Studio (its bundled JDK is used) or set JAVA_HOME to a JDK 25"
}

_ae_sdk() {
  if [ -z "${ANDROID_HOME:-}" ]; then
    for _ae_d in "${ANDROID_SDK_ROOT:-}" "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do
      if [ -n "$_ae_d" ] && [ -d "$_ae_d" ]; then ANDROID_HOME=$_ae_d; break; fi
    done
  fi
  [ -n "${ANDROID_HOME:-}" ] || { _ae_fail "no Android SDK found: set ANDROID_HOME"; return; }
  [ -d "$ANDROID_HOME" ] || _ae_fail "ANDROID_HOME=$ANDROID_HOME does not exist"
}

# $1 = repo root. Without these checks Gradle would download the missing JDK or SDK package by itself.
_ae_check() {
  _ae_want=$(sed -n 's/^toolchainVersion=//p' "$1/app/gradle/gradle-daemon-jvm.properties")
  _ae_have=$("$JAVA_HOME/bin/java" -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.specification.version = //p')
  [ "$_ae_have" = "$_ae_want" ] || {
    _ae_fail "JAVA_HOME=$JAVA_HOME is Java $_ae_have; app/gradle/gradle-daemon-jvm.properties asks for $_ae_want"; return; }
  _ae_v() { sed -n "s/^$1 = \"\(.*\)\".*/\1/p" "$2/app/gradle/libs.versions.toml"; }
  _ae_p="platforms/android-$(_ae_v compile-sdk "$1").$(_ae_v compile-api-minor "$1")"
  _ae_b="build-tools/$(_ae_v build-tools "$1")"
  for _ae_d in "$_ae_p" "$_ae_b"; do
    [ -d "$ANDROID_HOME/$_ae_d" ] || {
      _ae_fail "$ANDROID_HOME has no $_ae_d (versions: app/gradle/libs.versions.toml). Install it in Android Studio's SDK Manager, or set the version to an installed one."; return; }
  done
}

_ae_java && _ae_sdk && _ae_check "${REPO_ROOT:-$PWD}" &&
  export JAVA_HOME ANDROID_HOME && PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH" && export PATH
