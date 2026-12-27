# Source this file in Bash scripts. Settings stay local to that shell.
LOCKTEST_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export ANDROID_HOME="${LOCKTEST_SDK:-$LOCKTEST_ROOT/.tools/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_USER_HOME="$LOCKTEST_ROOT/.tools/android-user"
export GRADLE_USER_HOME="$LOCKTEST_ROOT/.tools/gradle-home"
if [[ -x /usr/libexec/java_home ]]; then
    export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
fi
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$LOCKTEST_ROOT/.tools/gradle-8.13/bin:$PATH"
